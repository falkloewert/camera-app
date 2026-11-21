package net.sourceforge.opencamera.test;

import net.sourceforge.opencamera.preview.Preview;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * Pure-JVM unit tests for Feature 8: double-tap on viewfinder switches front/back camera.
 */
public class DoubleTapCameraSwitchTest {

    @Test
    public void testSwitchesCameraInNormalViewfinder() {
        assertEquals(
                Preview.DoubleTapAction.SWITCH_CAMERA,
                Preview.resolveDoubleTapAction(false, false, true));
    }

    @Test
    public void testDoesNotSwitchWhenTouchCaptureEnabled() {
        assertEquals(
                Preview.DoubleTapAction.NONE,
                Preview.resolveDoubleTapAction(true, false, true));
    }

    @Test
    public void testDoesNotSwitchWhenPreviewPaused() {
        assertEquals(
                Preview.DoubleTapAction.NONE,
                Preview.resolveDoubleTapAction(false, true, true));
    }

    @Test
    public void testDoesNotSwitchWhenCameraSwitchDisallowed() {
        assertEquals(
                Preview.DoubleTapAction.NONE,
                Preview.resolveDoubleTapAction(false, false, false));
    }
}
