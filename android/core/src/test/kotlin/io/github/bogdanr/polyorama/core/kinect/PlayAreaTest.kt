package io.github.bogdanr.polyorama.core.kinect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayAreaTest {
    @Test fun ceilingMountAt30DegreesFitsAnAdultBetweenAboutTwoAndThreeMetres() {
        val a = assertNotNull(PlayArea.of(2.3f, -30f, 1.8f))
        assertEquals(1.89f, a.zNear, 0.05f)
        assertEquals(2.81f, a.zFar, 0.05f)
        // about 3 m wide in the middle of the band
        assertTrue(a.halfWidth(a.centre) * 2 in 2.6f..3.4f, "width ${a.halfWidth(a.centre) * 2}")
        assertTrue(a.inside(2.3f, 0f))
        assertTrue(!a.inside(1.5f, 0f) && !a.inside(3.2f, 0f) && !a.inside(2.3f, 1.6f))
    }

    @Test fun ceilingMountAt45DegreesFitsNoAdult() {
        assertNull(PlayArea.of(2.3f, -45f, 1.8f))
        // ...but a small child fits
        assertNotNull(PlayArea.of(2.3f, -45f, 1.1f))
    }

    @Test fun kidsFitAWiderBandThanAdults() {
        val adult = assertNotNull(PlayArea.of(2.3f, -30f, 1.8f))
        val kid = assertNotNull(PlayArea.of(2.3f, -30f, 1.2f))
        assertTrue(kid.zFar > adult.zFar)
        assertEquals(adult.zNear, kid.zNear, 1e-4f)
    }

    @Test fun wallMountLevelSeesPeopleFromAboutThreeMetres() {
        val a = assertNotNull(PlayArea.of(1.0f, 0f, 1.8f))
        assertEquals(2.74f, a.zNear, 0.05f)
        assertEquals(PlayArea.FAR_LIMIT, a.zFar, 1e-4f)
    }

    @Test fun unknownHeightHasNoBand() {
        assertNull(PlayArea.of(0f, -30f))
        assertNull(PlayArea.of(2.3f, Float.NaN))
    }

    @Test fun adviceFromGeometryAndFlags() {
        val a = assertNotNull(PlayArea.of(2.3f, -30f, 1.8f))
        assertEquals(PlayArea.Advice.OK, PlayArea.advise(a, 2.3f, 0f, false, false))
        assertEquals(PlayArea.Advice.AWAY_FROM_CAMERA, PlayArea.advise(a, 1.4f, 0f, false, false))
        assertEquals(PlayArea.Advice.TOWARDS_CAMERA, PlayArea.advise(a, 3.4f, 0f, false, false))
        // the Kinect's flags win: feet cut = too close, head cut from above = too far
        assertEquals(PlayArea.Advice.AWAY_FROM_CAMERA, PlayArea.advise(a, 2.3f, 0f, false, true))
        assertEquals(PlayArea.Advice.TOWARDS_CAMERA, PlayArea.advise(a, 2.3f, 0f, true, false))
        // off the side: back towards the middle
        assertEquals(PlayArea.Advice.TOWARDS_MINUS_X, PlayArea.advise(a, 2.3f, 1.6f, false, false))
        assertEquals(PlayArea.Advice.TOWARDS_PLUS_X, PlayArea.advise(a, 2.3f, -1.6f, false, false))
        // without geometry: flags only; a level camera with a cut head means too close
        assertEquals(PlayArea.Advice.OK, PlayArea.advise(null, 2.0f, 0f, false, false, 0f))
        assertEquals(PlayArea.Advice.AWAY_FROM_CAMERA, PlayArea.advise(null, 2.0f, 0f, true, false, 0f))
    }

    @Test fun adviceInRoomTermsFollowsTheMount() {
        val facingPeople = RoomFrame.DEFAULT
        val behind = RoomFrame.resolve(null, 2.3f, wallAhead = true)
        // a ceiling Kinect behind the players: away from it = towards the wall
        assertEquals(PlayArea.Move.TOWARDS_WALL, PlayArea.toRoom(PlayArea.Advice.AWAY_FROM_CAMERA, behind))
        assertEquals(PlayArea.Move.AWAY_FROM_WALL, PlayArea.toRoom(PlayArea.Advice.TOWARDS_CAMERA, behind))
        // a Kinect on the wall: away from it = away from the wall
        assertEquals(PlayArea.Move.AWAY_FROM_WALL, PlayArea.toRoom(PlayArea.Advice.AWAY_FROM_CAMERA, facingPeople))
        // sideways flips with the image
        assertEquals(PlayArea.Move.LEFT, PlayArea.toRoom(PlayArea.Advice.TOWARDS_MINUS_X, facingPeople))
        assertEquals(PlayArea.Move.RIGHT, PlayArea.toRoom(PlayArea.Advice.TOWARDS_MINUS_X, behind))
    }
}
