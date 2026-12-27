// Artificial room for the sweep trial (#268), ray traced, with known poses and near posts. Rough tool, not part of the checks:
// copy it to rust/panorama-stitcher/examples/, then cargo run --release --example synth -- outdir path step radius near|room|far
// (path: level, circle, roll, free, lift, slide, snake).
use panorama_stitcher::math::{CameraModel, CameraPose, Mat3, Vec3};
use panorama_stitcher::CameraPose as P;
fn hash(a:i64,b:i64,c:i64)->f64{let mut h=(a.wrapping_mul(374761393)^b.wrapping_mul(668265263)^c.wrapping_mul(2147483647)) as u64;h=(h^(h>>13)).wrapping_mul(1274126177);((h^(h>>16))&0xffff) as f64/65535.0}
fn noise(x:f64,y:f64,s:i64)->f64{let(i,j)=(x.floor(),y.floor());let(f,g)=(x-i,y-j);let(i,j)=(i as i64,j as i64);let f=f*f*(3.-2.*f);let g=g*g*(3.-2.*g);
 (hash(i,j,s)*(1.-f)+hash(i+1,j,s)*f)*(1.-g)+(hash(i,j+1,s)*(1.-f)+hash(i+1,j+1,s)*f)*g}
fn shade(u:f64,v:f64,s:i64)->[f64;3]{ // wall with pictures, boards and grain
 let mut c=[150.+20.*(s%3) as f64,140.+12.*(s%4) as f64,125.+15.*(s%2) as f64];
 let g=noise(u*3.,v*3.,s)*30.+noise(u*14.,v*14.,s+9)*22.+noise(u*60.,v*60.,s+5)*14.-33.;
 let (a,b)=((u/0.9).floor() as i64,(v/0.7).floor() as i64); let (fu,fv)=((u/0.9).rem_euclid(1.),(v/0.7).rem_euclid(1.));
 if hash(a,b,s+77)>0.45&&fu>0.2&&fu<0.8&&fv>0.2&&fv<0.8{c=[60.+180.*hash(a,b,1),60.+180.*hash(a,b,2),60.+180.*hash(a,b,3)]; if fu<0.23||fu>0.77||fv<0.24||fv>0.76{c=[35.,30.,28.]}}
 if (u/1.8).rem_euclid(1.)<0.02{c=[40.,38.,36.]}
 c.map(|x|(x+g).clamp(0.,255.))}
fn trace(o:Vec3,d:Vec3,half:[f64;3],post:bool)->[f64;3]{
 let oo=[o.x,o.y,o.z];let dd=[d.x,d.y,d.z];let mut t=1e9;let mut hit=(0,0.,0.);
 for k in 0..3{ if dd[k].abs()<1e-9{continue} let w=half[k]*dd[k].signum(); let q=(w-oo[k])/dd[k]; if q>0.&&q<t{t=q;let p=[oo[0]+q*dd[0],oo[1]+q*dd[1],oo[2]+q*dd[2]];
   hit=(k as i64*2+(dd[k]>0.) as i64,p[(k+1)%3],p[(k+2)%3]); if k==0{hit=(hit.0,p[2],p[1])} if k==2{hit=(hit.0,p[0],p[1])}}}
 let mut c=shade(hit.1,hit.2,hit.0+3);
 if post{ // slim near things 1.3 m away
  for a in [-20f64,25.]{let (cx,cz)=(1.3*a.to_radians().sin(),1.3*a.to_radians().cos()); let r=0.06;
   let (ox,oz)=(o.x-cx,o.z-cz);let aa=d.x*d.x+d.z*d.z;let b=ox*d.x+oz*d.z;let cc=ox*ox+oz*oz-r*r;let q=b*b-aa*cc;if q>0.{let s=(-b-q.sqrt())/aa;if s>0.&&s<t{let y=o.y+s*d.y; if y<0.2{t=s;c=shade((ox+s*d.x).atan2(oz+s*d.z)*0.3,y,20).map(|v|v*0.6)}}}}}
 c}
fn main(){let a:Vec<String>=std::env::args().skip(1).collect();let(out,path,step,radius)=(&a[0],&a[1],a[2].parse::<f64>().unwrap(),a[3].parse::<f64>().unwrap());
 let half=match a[4].as_str(){"room"|"near"=>[2.5,1.4,3.0],_=>[14.,9.,17.]};let post=a[4]=="near";
 std::fs::create_dir_all(out).unwrap();let(w,h,hf)=(1224u32,1632u32,54.7);
 let n=(90./step).round() as usize;let mut list=String::new();let mut truth=String::new();
 let base=Mat3::camera_to_world(-40f64.to_radians(),-45f64.to_radians(),0.);
 for i in 0..=n{let t=i as f64/n as f64;let r=match path.as_str(){
  "level"=>Mat3::camera_to_world((-45.+90.*t).to_radians(),(4.*(5.*t).sin()).to_radians(),(3.*(7.*t).sin()).to_radians()),
  "circle"=>Mat3::camera_to_world((-45.+90.*t).to_radians(),-45f64.to_radians(),0.),
  "roll"=>base.mul_mat(Mat3::rot_yaw((80.*t).to_radians())),
  "free"=>Mat3::camera_to_world((-45.+90.*t).to_radians(),(-45.+18.*t+6.*(9.*t).sin()).to_radians(),(12.*(5.*t).sin()).to_radians()),
  "lift"|"slide"|"snake"=>Mat3::camera_to_world(0.,0.,0.),
  _=>panic!()};
  let p=CameraPose::from_matrix(r);let f=p.forward();let o=match path.as_str(){"lift"=>Vec3::new(0.,-1.0+1.8*t,0.),"slide"=>Vec3::new(-1.2+2.4*t,0.,-0.5),
   "snake"=>Vec3::new(-1.2+2.4*t,0.5*(t*9.4).sin(),-0.8),_=>Vec3::new(f.x*radius,f.y*radius,f.z*radius)};
  let cam=CameraModel::new(w,h,hf,p);let mut px=vec![0u8;(w*h*3) as usize];
  std::thread::scope(|s|for(k,ch)in px.chunks_mut((w*3*102) as usize).enumerate(){let cam=&cam;s.spawn(move||for(q,c)in ch.chunks_mut(3).enumerate(){let(x,y)=(q as u32%w,q as u32/w+k as u32*102);
   let mut m=[0.;3];for(dx,dy)in[(-0.25,-0.25),(0.25,0.25)]{let v=trace(o,cam.pixel_to_world(x as f64+dx,y as f64+dy),half,post);for n in 0..3{m[n]+=v[n]/2.}}
   for n in 0..3{c[n]=m[n] as u8}});});
  image::RgbImage::from_raw(w,h,px).unwrap().save(format!("{out}/{i:04}.jpg")).unwrap();
  // sensor: slow drift and jitter
  let e=|k:f64|0.12*((i as f64*1.7+k*5.1).sin()+(i as f64*0.61+k*2.3).cos());
  let q=P::new(p.yaw_deg+e(0.)+0.6*t,p.pitch_deg+e(1.),p.roll_deg+e(2.));
  list+=&format!("{i:04}.jpg {} {} {} 55.6\n",q.yaw_deg,q.pitch_deg,q.roll_deg);
  truth+=&format!("{i:04}.jpg {} {} {} {hf}\n",p.yaw_deg,p.pitch_deg,p.roll_deg);}
 for (every,name) in [(1.0,"1"),(2.5,"2.5"),(5.0,"5"),(10.0,"10")]{let mut last=-99.;let mut s=String::new();for(i,l)in list.lines().enumerate(){let d=i as f64*step;if d-last>=every-1e-6{last=d;s+=l;s+="\n"}}std::fs::write(format!("{out}/{name}.txt"),s).unwrap();}
 std::fs::write(format!("{out}/truth.txt"),truth).unwrap();}
