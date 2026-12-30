use crate::auth::{constant_time_eq, random_hex};
use std::fs::File;
use std::io::{self, Read, Write};
use std::net::{SocketAddr, TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::thread;

pub struct ViewerHandle {
    pub local_addr: SocketAddr,
    pub token: String,
    shutdown: Arc<AtomicBool>,
    join: Option<thread::JoinHandle<()>>,
}

impl ViewerHandle {
    pub fn url(&self) -> String {
        format!(
            "http://127.0.0.1:{}/?t={}",
            self.local_addr.port(),
            self.token
        )
    }

    pub fn stop(&mut self) {
        self.shutdown.store(true, Ordering::SeqCst);
        let _ = TcpStream::connect(self.local_addr);
        if let Some(j) = self.join.take() {
            let _ = j.join();
        }
    }
}

impl Drop for ViewerHandle {
    fn drop(&mut self) {
        self.stop();
    }
}

/// Starts a loopback-only HTTP server for viewing one Gaussian-Splat PLY file in a browser.
/// Guards against DNS rebinding via strict `Host` validation + a 128-bit random URL token.
pub fn start_viewer(ply_path: &Path) -> Result<ViewerHandle, String> {
    if !ply_path.is_file() {
        return Err(format!("PLY file not found: {}", ply_path.display()));
    }
    let token = random_hex(16)?;
    let listener = TcpListener::bind("127.0.0.1:0").map_err(|e| e.to_string())?;
    let local_addr = listener.local_addr().map_err(|e| e.to_string())?;
    let shutdown = Arc::new(AtomicBool::new(false));
    let shutdown_bg = Arc::clone(&shutdown);
    let ply_owned = ply_path.to_path_buf();
    let token_bg = token.clone();
    let port = local_addr.port();

    let join = thread::spawn(move || {
        for incoming in listener.incoming() {
            if shutdown_bg.load(Ordering::SeqCst) {
                break;
            }
            let Ok(stream) = incoming else { continue };
            let ply = ply_owned.clone();
            let tok = token_bg.clone();
            thread::spawn(move || {
                let _ = handle_viewer_conn(stream, &ply, &tok, port);
            });
        }
    });

    Ok(ViewerHandle {
        local_addr,
        token,
        shutdown,
        join: Some(join),
    })
}

fn valid_host(host: &str, port: u16) -> bool {
    let expected_ip = format!("127.0.0.1:{port}");
    let expected_local = format!("localhost:{port}");
    host.eq_ignore_ascii_case(&expected_ip) || host.eq_ignore_ascii_case(&expected_local)
}

fn query_token(target: &str) -> Option<&str> {
    let q = target.split_once('?')?.1;
    for pair in q.split('&') {
        if let Some(val) = pair.strip_prefix("t=") {
            return Some(val);
        }
    }
    None
}

fn handle_viewer_conn(
    mut stream: TcpStream,
    ply_path: &PathBuf,
    expected_token: &str,
    port: u16,
) -> io::Result<()> {
    let mut buf = [0u8; 4096];
    let n = stream.read(&mut buf)?;
    if n == 0 {
        return Ok(());
    }
    let text = String::from_utf8_lossy(&buf[..n]);
    let mut lines = text.split("\r\n");
    let Some(req_line) = lines.next() else {
        return Ok(());
    };
    let mut parts = req_line.split_whitespace();
    let method = parts.next().unwrap_or("");
    let target = parts.next().unwrap_or("");

    let mut host = "";
    for line in lines {
        if line.is_empty() {
            break;
        }
        if let Some((k, v)) = line.split_once(':') {
            if k.eq_ignore_ascii_case("host") {
                host = v.trim();
            }
        }
    }

    if !valid_host(host, port) {
        return write_plain(&mut stream, "403 Forbidden", "invalid host");
    }
    let got_token = query_token(target).unwrap_or("");
    if !constant_time_eq(got_token.as_bytes(), expected_token.as_bytes()) {
        return write_plain(&mut stream, "403 Forbidden", "invalid token");
    }
    if method != "GET" {
        return write_plain(&mut stream, "405 Method Not Allowed", "method not allowed");
    }
    let path = target.split('?').next().unwrap_or("/");
    match path {
        "/" => {
            let html = VIEWER_HTML.replace("__TOKEN__", expected_token);
            write!(
                stream,
                "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n",
                html.len()
            )?;
            stream.write_all(html.as_bytes())?;
            stream.flush()
        }
        "/room.ply" => {
            let mut file = File::open(ply_path)?;
            let len = file.metadata()?.len();
            write!(
                stream,
                "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: {len}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
            )?;
            io::copy(&mut file, &mut stream)?;
            stream.flush()
        }
        _ => write_plain(&mut stream, "404 Not Found", "not found"),
    }
}

fn write_plain(stream: &mut TcpStream, status: &str, body: &str) -> io::Result<()> {
    write!(
        stream,
        "HTTP/1.1 {status}\r\nContent-Type: text/plain\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
        body.len()
    )?;
    stream.flush()
}

/// Self-contained WebGL 2 Gaussian-Splat PLY viewer (reads binary PLY directly in browser).
const VIEWER_HTML: &str = r#"<!doctype html>
<html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Room scan · 3D Viewer</title>
<style>
*{box-sizing:border-box}html,body{margin:0;height:100%;background:#000;color:#fff;font:15px/1.4 system-ui,sans-serif;overflow:hidden}
canvas{position:fixed;inset:0;width:100%;height:100%;touch-action:none;cursor:grab}canvas:active{cursor:grabbing}
#bar{position:fixed;left:50%;bottom:20px;transform:translateX(-50%);display:flex;gap:8px}
button{font:inherit;color:#fff;background:rgba(20,20,20,.78);border:0;border-radius:24px;min-height:44px;padding:0 18px;cursor:pointer}
button:hover{background:rgba(60,60,60,.88)}
#load{position:fixed;inset:0;display:grid;place-content:center;text-align:center;padding:24px}
#hint{position:fixed;left:50%;bottom:74px;transform:translateX(-50%);font-size:13px;text-shadow:0 0 6px #000}
[hidden]{display:none!important}
</style></head><body>
<canvas id="c"></canvas><div id="load">Loading 3D room…</div>
<div id="hint" hidden>Drag to look · W A S D move · E / Q up &amp; down · Wheel forward</div>
<div id="bar" hidden><button id="home">Reset</button><button id="full">Fullscreen</button></div>
<script>
const $=i=>document.getElementById(i),canvas=$('c'),COLS=512,FOV=1.35;
const VERT=`#version 300 es
precision highp float;precision highp int;precision highp sampler2DArray;
layout(location=0) in uint index;uniform sampler2DArray shape;uniform sampler2D base;
uniform vec3 eye,right,up,forward;uniform vec2 screen;uniform float focal;
out vec2 offset;flat out vec4 color;
void main(){gl_Position=vec4(2.,2.,2.,1.);ivec2 at=ivec2(int(index)&511,int(index)>>9);
vec4 c=texelFetch(shape,ivec3(at,0),0);vec3 d=c.xyz-eye;
vec3 p=vec3(dot(d,right),dot(d,up),dot(d,forward));if(p.z<.1)return;vec2 mid=focal*p.xy/p.z;
vec4 a=texelFetch(shape,ivec3(at,1),0),b=texelFetch(shape,ivec3(at,2),0);
mat3 cov=mat3(a.x,a.y,a.z,a.y,a.w,b.x,a.z,b.x,b.y);vec2 lim=.65*screen/focal,q=clamp(p.xy/p.z,-lim,lim);
float s=focal/p.z;vec3 ju=s*(right-q.x*forward),jv=s*(up-q.y*forward),cu=cov*ju;
float uu=dot(cu,ju),uv=dot(cu,jv),vv=dot(cov*jv,jv),sharp=max(uu*vv-uv*uv,0.);
uu+=.1;vv+=.1;float al=min(c.w*sqrt(sharp/(uu*vv-uv*uv)),.999);if(al<1./255.)return;
float mean=.5*(uu+vv),spr=length(vec2(.5*(uu-vv),uv)),maj=mean+spr,mnr=max(mean-spr,.05);
vec2 ax=abs(uv)>1e-5*maj?normalize(vec2(uv,maj-uu)):(uu>=vv?vec2(1.,0.):vec2(0.,1.));
float reach=sqrt(2.*log(255.*al));offset=(vec2(float(gl_VertexID&1),float(gl_VertexID>>1))*2.-1.)*reach;
vec2 px=mid+ax*offset.x*sqrt(maj)+vec2(-ax.y,ax.x)*offset.y*sqrt(mnr);
color=vec4(clamp(vec3(.5)+.2820948*texelFetch(base,at,0).rgb,0.,1.),al);gl_Position=vec4(2.*px/screen,0.,1.);}`;
const FRAG=`#version 300 es
precision highp float;in vec2 offset;flat in vec4 color;out vec4 o;
void main(){float a=color.a*exp(-.5*dot(offset,offset));if(a<1./255.)discard;o=vec4(color.rgb*a,a);}`;
const sorter=()=>{let c,n;onmessage=({data})=>{if(data.centers){c=data.centers;n=c.length/4;return}
 const [x,y,z]=data.dir,k=new Float32Array(n),o=new Uint32Array(n),h=new Uint32Array(65537);let lo=1e9,hi=-1e9;
 for(let i=0;i<n;i++){const v=k[i]=c[4*i]*x+c[4*i+1]*y+c[4*i+2]*z;if(v<lo)lo=v;if(v>hi)hi=v}
 const s=65535/(hi-lo||1);for(let i=0;i<n;i++)h[(k[i]=(hi-k[i])*s|0)+1]++;for(let i=0;i<65536;i++)h[i+1]+=h[i];
 for(let i=0;i<n;i++)o[h[k[i]]++]=i;postMessage(o,[o.buffer])}};
function parsePly(buf){
 const bytes=new Uint8Array(buf);let end=-1;const needle=new TextEncoder().encode('end_header\n');
 outer:for(let i=0;i<Math.min(bytes.length,8192);i++){for(let j=0;j<needle.length;j++)if(bytes[i+j]!==needle[j])continue outer;end=i+needle.length;break}
 if(end<0)throw Error('Invalid PLY header');
 const head=new TextDecoder().decode(bytes.subarray(0,end)).split(/\r?\n/);
 const names=head.filter(l=>l.startsWith('property ')).map(l=>l.trim().split(/\s+/).at(-1));
 const n=parseInt(head.find(l=>l.startsWith('element vertex ')).split(/\s+/).at(-1),10);
 const startLine=head.find(l=>l.includes('Room scan start'));
 const start=startLine?startLine.trim().split(/\s+/).slice(4).map(Number):[0,0,0,0,0,-1];
 const col=Object.fromEntries(names.map((k,i)=>[k,i])),stride=names.length;
 const f=new Float32Array(buf,end,n*stride),rows=Math.ceil(n/COLS),N=COLS*rows;
 const shape=new Float32Array(N*12),base=new Float32Array(N*4);
 const ix=col.x,iy=col.y,iz=col.z,io=col.opacity,is0=col.scale_0,is1=col.scale_1,is2=col.scale_2;
 const ir0=col.rot_0,ir1=col.rot_1,ir2=col.rot_2,ir3=col.rot_3,id0=col.f_dc_0,id1=col.f_dc_1,id2=col.f_dc_2;
 for(let i=0;i<n;i++){const o=i*stride;
  const x=f[o+ix],y=f[o+iy],z=f[o+iz],al=1/(1+Math.exp(-f[o+io]));
  const s0=Math.exp(f[o+is0]),s1=Math.exp(f[o+is1]),s2=Math.exp(f[o+is2]);
  let rw=f[o+ir0],rx=f[o+ir1],ry=f[o+ir2],rz=f[o+ir3],rl=Math.hypot(rw,rx,ry,rz)||1;
  rw/=rl;rx/=rl;ry/=rl;rz/=rl;
  const r00=(1-2*(ry*ry+rz*rz))*s0,r01=2*(rx*ry-rw*rz)*s1,r02=2*(rx*rz+rw*ry)*s2;
  const r10=2*(rx*ry+rw*rz)*s0,r11=(1-2*(rx*rx+rz*rz))*s1,r12=2*(ry*rz-rw*rx)*s2;
  const r20=2*(rx*rz-rw*ry)*s0,r21=2*(ry*rz+rw*rx)*s1,r22=(1-2*(rx*rx+ry*ry))*s2;
  const c00=r00*r00+r01*r01+r02*r02,c01=r00*r10+r01*r11+r02*r12,c02=r00*r20+r01*r21+r02*r22;
  const c11=r10*r10+r11*r11+r12*r12,c12=r10*r20+r11*r21+r12*r22,c22=r20*r20+r21*r21+r22*r22;
  const p0=i*4,p1=(N+i)*4,p2=(2*N+i)*4;
  shape[p0]=x;shape[p0+1]=y;shape[p0+2]=z;shape[p0+3]=al;
  shape[p1]=c00;shape[p1+1]=c01;shape[p1+2]=c02;shape[p1+3]=c11;
  shape[p2]=c12;shape[p2+1]=c22;
  base[p0]=f[o+id0];base[p0+1]=f[o+id1];base[p0+2]=f[o+id2];base[p0+3]=1;
 }
 return{count:n,rows,start,shape,base};
}
async function main(){
 const gl=canvas.getContext('webgl2',{antialias:false,alpha:false,powerPreference:'high-performance'});
 if(!gl)throw Error('WebGL 2 required');
 const r=await fetch('/room.ply?t=__TOKEN__');if(!r.ok)throw Error('HTTP '+r.status);
 const m=parsePly(await r.arrayBuffer());
 const prog=(v,f)=>{const p=gl.createProgram();for(const[t,s]of[[gl.VERTEX_SHADER,v],[gl.FRAGMENT_SHADER,f]]){
  const h=gl.createShader(t);gl.shaderSource(h,s);gl.compileShader(h);if(!gl.getShaderParameter(h,gl.COMPILE_STATUS))throw Error(gl.getShaderInfoLog(h));gl.attachShader(p,h)}
  gl.linkProgram(p);const u={};for(let i=0;i<gl.getProgramParameter(p,gl.ACTIVE_UNIFORMS);i++){const k=gl.getActiveUniform(p,i).name;u[k]=gl.getUniformLocation(p,k)}return{p,u}};
 const tex=t=>{const x=gl.createTexture();gl.bindTexture(t,x);gl.texParameteri(t,gl.TEXTURE_MIN_FILTER,gl.NEAREST);gl.texParameteri(t,gl.TEXTURE_MAG_FILTER,gl.NEAREST);return x};
 const A=gl.TEXTURE_2D_ARRAY,T=gl.TEXTURE_2D;
 const shape=tex(A);gl.texStorage3D(A,1,gl.RGBA32F,COLS,m.rows,3);gl.texSubImage3D(A,0,0,0,0,COLS,m.rows,3,gl.RGBA,gl.FLOAT,m.shape);
 const base=tex(T);gl.texStorage2D(T,1,gl.RGBA32F,COLS,m.rows);gl.texSubImage2D(T,0,0,0,COLS,m.rows,gl.RGBA,gl.FLOAT,m.base);
 const sp=prog(VERT,FRAG),order=gl.createBuffer();gl.bindBuffer(gl.ARRAY_BUFFER,order);gl.bufferData(gl.ARRAY_BUFFER,m.count*4,gl.DYNAMIC_DRAW);
 const quad=gl.createVertexArray();gl.bindVertexArray(quad);gl.enableVertexAttribArray(0);gl.vertexAttribIPointer(0,1,gl.UNSIGNED_INT,0,0);gl.vertexAttribDivisor(0,1);
 const w=new Worker(URL.createObjectURL(new Blob([`(${sorter})()`])));w.postMessage({centers:m.shape.slice(0,m.count*4)});
 let next=null,ready=false,busy=false,sortedFor=null,dirty=true,eye,yaw,pitch;w.onmessage=e=>{next=e.data;busy=false;dirty=true};
 const norm=v=>{const l=Math.hypot(...v)||1;return v.map(a=>a/l)};
 const home=()=>{eye=m.start.slice(0,3);const d=norm(m.start.slice(3));yaw=Math.atan2(d[0],-d[2]);pitch=Math.asin(Math.max(-1,Math.min(1,d[1])));dirty=true};
 const axes=()=>{const c=Math.cos(pitch),f=[Math.sin(yaw)*c,Math.sin(pitch),-Math.cos(yaw)*c],r=[Math.cos(yaw),0,Math.sin(yaw)];return{f,r,u:[-Math.sin(yaw)*Math.sin(pitch),c,Math.cos(yaw)*Math.sin(pitch)]}};
 const go=(x,y,z)=>{const{r,f}=axes();eye=eye.map((v,i)=>v+r[i]*x+f[i]*z+(i==1?y:0));dirty=true};
 const focal=(W,H)=>Math.max(W,H)/(2*Math.tan(FOV/2));const ptr=new Map(),keys=new Set();
 const MOVE={KeyW:[0,0,1],ArrowUp:[0,0,1],KeyS:[0,0,-1],ArrowDown:[0,0,-1],KeyA:[-1,0,0],KeyD:[1,0,0],KeyE:[0,.6,0],KeyQ:[0,-.6,0]};
 canvas.onpointerdown=e=>{canvas.setPointerCapture(e.pointerId);ptr.set(e.pointerId,[e.clientX,e.clientY])};
 canvas.onpointerup=canvas.onpointercancel=e=>ptr.delete(e.pointerId);
 canvas.onpointermove=e=>{const o=ptr.get(e.pointerId);if(!o)return;const k=1/focal(innerWidth,innerHeight),dx=(e.clientX-o[0])*k,dy=(e.clientY-o[1])*k;ptr.set(e.pointerId,[e.clientX,e.clientY]);yaw-=dx;pitch=Math.max(-1.5,Math.min(1.5,pitch+dy));dirty=true};
 canvas.addEventListener('wheel',e=>{e.preventDefault();go(0,0,-e.deltaY*.0015)},{passive:false});
 addEventListener('keydown',e=>{if(MOVE[e.code]){e.preventDefault();keys.add(e.code)}});addEventListener('keyup',e=>keys.delete(e.code));addEventListener('resize',()=>dirty=true);
 $('home').onclick=home;$('full').onclick=()=>document.fullscreenElement?document.exitFullscreen():document.documentElement.requestFullscreen();
 home();$('load').hidden=true;$('bar').hidden=$('hint').hidden=false;
 let last=performance.now();const tick=now=>{const dt=Math.min(.1,(now-last)/1000);last=now;
  if(keys.size){let v=[0,0,0];for(const k of keys)(MOVE[k]||[0,0,0]).forEach((a,i)=>v[i]+=a*1.4*dt);go(...v)}
  if(dirty){dirty=false;const px=Math.min(devicePixelRatio,1600/Math.max(innerWidth,innerHeight)),W=Math.round(innerWidth*px),H=Math.round(innerHeight*px);
   if(canvas.width!=W||canvas.height!=H){canvas.width=W;canvas.height=H}
   const{f,r,u}=axes();if(!busy&&(!sortedFor||(sortedFor[0]-f[0])**2+(sortedFor[1]-f[1])**2+(sortedFor[2]-f[2])**2>3e-4)){sortedFor=f;busy=true;w.postMessage({dir:f})}
   if(next){gl.bindBuffer(gl.ARRAY_BUFFER,order);gl.bufferSubData(gl.ARRAY_BUFFER,0,next);next=null;ready=true}
   gl.viewport(0,0,W,H);gl.clearColor(0,0,0,1);gl.clear(gl.COLOR_BUFFER_BIT);
   if(ready){gl.enable(gl.BLEND);gl.blendFunc(gl.ONE,gl.ONE_MINUS_SRC_ALPHA);gl.useProgram(sp.p);gl.bindVertexArray(quad);
    gl.activeTexture(gl.TEXTURE0);gl.bindTexture(A,shape);gl.uniform1i(sp.u.shape,0);
    gl.activeTexture(gl.TEXTURE1);gl.bindTexture(T,base);gl.uniform1i(sp.u.base,1);
    gl.uniform3fv(sp.u.eye,eye);gl.uniform3fv(sp.u.right,r);gl.uniform3fv(sp.u.up,u);gl.uniform3fv(sp.u.forward,f);
    gl.uniform2f(sp.u.screen,W,H);gl.uniform1f(sp.u.focal,focal(W,H));gl.drawArraysInstanced(gl.TRIANGLE_STRIP,0,4,m.count)}}
  requestAnimationFrame(tick)};requestAnimationFrame(tick);
}
main().catch(e=>{$('load').hidden=false;$('load').textContent='Error: '+e.message});
</script></body></html>"#;
