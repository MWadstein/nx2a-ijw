"""The physical controller's keys: the player's own bindings, the default dictionary and the calibration.

The rules are pure C (nxnative/dm/android/pad_map.h): the phone's front end uses them, and here they are
compiled on the host and checked. The default dictionary is the Switch's layout by position: X on top, Y on
the left, A on the right, B at the bottom (the game speaks Switch positions; what the controller prints on
its buttons is only a sticker).

The position comes from the scan code, which is the same on every controller. Android's key codes only say
what the system calls a button, and that is not the same everywhere - the Nintendo controller calls the top
button BUTTON_Y - so they are only the fallback for the buttons that carry no scan code (the d-pad).
"""
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import host_cc  # noqa: E402

ROOT = Path(__file__).resolve().parents[1]
HDR = ROOT / 'nxnative/dm/android/pad_map.h'
DM = ROOT / 'nxnative/dm/host'

HARNESS = r'''
#include "pad_map.h"
#include <assert.h>
#include <stdio.h>
#include <string.h>

static void defaults(void) {
    // By position: the scan code says where the button IS (the same on every controller).
    // The Switch's arrangement: X on top, Y on the left, A on the right, B at the bottom.
    assert(pad_default_bit(PAD_SCAN_SOUTH, 0, 0, 0, 0) == DM_BTN_B);
    assert(pad_default_bit(PAD_SCAN_EAST, 0, 0, 0, 0) == DM_BTN_A);
    assert(pad_default_bit(PAD_SCAN_NORTH, 0, 0, 0, 0) == DM_BTN_X);
    assert(pad_default_bit(PAD_SCAN_WEST, 0, 0, 0, 0) == DM_BTN_Y);
    assert(pad_default_bit(PAD_SCAN_L1, 0, 0, 0, 0) == DM_BTN_L);
    assert(pad_default_bit(PAD_SCAN_R1, 0, 0, 0, 0) == DM_BTN_R);
    assert(pad_default_bit(PAD_SCAN_L2, 0, 0, 0, 0) == DM_BTN_ZL);
    assert(pad_default_bit(PAD_SCAN_R2, 0, 0, 0, 0) == DM_BTN_ZR);
    assert(pad_default_bit(PAD_SCAN_L3, 0, 0, 0, 0) == DM_BTN_LS);
    assert(pad_default_bit(PAD_SCAN_R3, 0, 0, 0, 0) == DM_BTN_RS);
    assert(pad_default_bit(PAD_SCAN_START, 0, 0, 0, 0) == DM_BTN_PLUS);
    assert(pad_default_bit(PAD_SCAN_SELECT, 0, 0, 0, 0) == DM_BTN_MINUS);

    // The position wins over the key code's name: a controller whose key layout calls the top
    // button BUTTON_Y (the Nintendo one does) still gets X there.
    assert(pad_default_bit(PAD_SCAN_NORTH, PAD_KEY_BUTTON_Y, 0, 0, 0) == DM_BTN_X);
    assert(pad_default_bit(PAD_SCAN_WEST, PAD_KEY_BUTTON_X, 0, 0, 0) == DM_BTN_Y);
    assert(pad_default_bit(PAD_SCAN_NORTH, PAD_KEY_BUTTON_X, 0, 0, 0) == DM_BTN_X);
    assert(pad_default_bit(PAD_SCAN_SOUTH, PAD_KEY_BUTTON_A, 0, 0, 0) == DM_BTN_B);

    // No scan code (the d-pad has none): the key code's name it is.
    assert(pad_default_bit(0, PAD_KEY_DPAD_UP, 0, 0, 0) == DM_BTN_UP);
    assert(pad_default_bit(0, PAD_KEY_DPAD_DOWN, 0, 0, 0) == DM_BTN_DOWN);
    assert(pad_default_bit(0, PAD_KEY_DPAD_LEFT, 0, 0, 0) == DM_BTN_LEFT);
    assert(pad_default_bit(0, PAD_KEY_DPAD_RIGHT, 0, 0, 0) == DM_BTN_RIGHT);
    assert(pad_default_bit(0, 9999, 0, 0, 0) == 0);
    assert(pad_default_bit(9999, 0, 0, 0, 0) == 0);

    // by print (deprecated): the Xbox print - A at the bottom, B on the right, Y on top, X on the left
    assert(pad_default_bit(PAD_SCAN_SOUTH, 0, 1, 0, 0) == DM_BTN_A);
    assert(pad_default_bit(PAD_SCAN_EAST, 0, 1, 0, 0) == DM_BTN_B);
    assert(pad_default_bit(PAD_SCAN_NORTH, 0, 1, 0, 0) == DM_BTN_Y);
    assert(pad_default_bit(PAD_SCAN_WEST, 0, 1, 0, 0) == DM_BTN_X);
    assert(pad_default_bit(PAD_SCAN_L1, 0, 1, 0, 0) == DM_BTN_L);
    assert(pad_default_bit(PAD_SCAN_START, 0, 1, 0, 0) == DM_BTN_PLUS);
    assert(pad_default_bit(0, 9999, 1, 0, 0) == 0);

    // A controller that reports by its print (the firmware puts the letter in the code: the button
    // printed X is 307, the one printed Y is 308): the top and the left swap around.
    assert(pad_default_bit(PAD_SCAN_NORTH, 0, 0, 1, 0) == DM_BTN_Y);
    assert(pad_default_bit(PAD_SCAN_WEST, 0, 0, 1, 0) == DM_BTN_X);
    assert(pad_default_bit(PAD_SCAN_SOUTH, 0, 0, 1, 0) == DM_BTN_B);
    assert(pad_default_bit(PAD_SCAN_EAST, 0, 0, 1, 0) == DM_BTN_A);
    assert(pad_default_bit(PAD_SCAN_NORTH, 0, 1, 1, 0) == DM_BTN_X);
    assert(pad_default_bit(PAD_SCAN_WEST, 0, 1, 1, 0) == DM_BTN_Y);
    assert(pad_default_bit(PAD_SCAN_SOUTH, 0, 1, 1, 0) == DM_BTN_A);
    assert(pad_default_bit(PAD_SCAN_EAST, 0, 1, 1, 0) == DM_BTN_B);
    // the key code's name is the print there: BUTTON_X is the button printed X
    assert(pad_default_bit(0, PAD_KEY_BUTTON_X, 1, 1, 0) == DM_BTN_X);
    assert(pad_default_bit(0, PAD_KEY_BUTTON_Y, 1, 1, 0) == DM_BTN_Y);
    assert(pad_default_bit(0, PAD_KEY_BUTTON_X, 0, 1, 0) == DM_BTN_Y);
    assert(pad_default_bit(0, PAD_KEY_BUTTON_Y, 0, 1, 0) == DM_BTN_X);
    // a pad whose key codes carry its print (a Nintendo pad): the names are the letters on the buttons, so they are
    // the game's keys as they stand, in both label modes
    assert(pad_default_bit(0, PAD_KEY_BUTTON_A, 0, 0, 1) == DM_BTN_A);
    assert(pad_default_bit(0, PAD_KEY_BUTTON_B, 0, 0, 1) == DM_BTN_B);
    assert(pad_default_bit(0, PAD_KEY_BUTTON_X, 0, 0, 1) == DM_BTN_X);
    assert(pad_default_bit(0, PAD_KEY_BUTTON_Y, 0, 0, 1) == DM_BTN_Y);
    assert(pad_default_bit(0, PAD_KEY_BUTTON_A, 1, 1, 1) == DM_BTN_A);
    // the rest of the keys are the same either way
    assert(pad_default_bit(0, PAD_KEY_BUTTON_L2, 0, 0, 1) == DM_BTN_ZL);
}

static void table(void) {
    pad_map_t map;
    const char *spec =
        "v1\n"
        "dev 3 labels=1 dz=0.15 tr=0.55 player=1\n"
        "bind scan:305 a\n"
        "unbind scan:314\n"
        "dev 7 labels=0 dz=0.12 tr=0.5 player=-1\n"
        "dev 11 labels=1 coded=1\n"
        "dev 13 labels=0 keylabels=1\n";
    assert(pad_map_parse(&map, spec) == 4);

    // the device's own table: the binding wins over the dictionary
    assert(pad_map_key_bit(&map, 3, 305, 97) == DM_BTN_A);
    // a key the player did not touch: the dictionary, by print for this device (labels=1): Y on top
    assert(pad_map_key_bit(&map, 3, 307, 99) == DM_BTN_Y);
    // a disabled source: nothing
    assert(pad_map_key_bit(&map, 3, 314, 109) == 0);
    // the other device: by position, and its own table
    assert(pad_map_key_bit(&map, 7, 305, 97) == DM_BTN_A);
    assert(pad_map_key_bit(&map, 7, 0, 96) == DM_BTN_B);
    // by position is the Switch's arrangement: X on top, Y on the left
    assert(pad_map_key_bit(&map, 7, 307, 99) == DM_BTN_X);
    assert(pad_map_key_bit(&map, 7, 308, 100) == DM_BTN_Y);
    // a device without a table: the dictionary, by position
    assert(pad_map_key_bit(&map, 9, 0, 96) == DM_BTN_B);

    // a controller that reports by its print: the top button (307) is the one printed X
    assert(pad_map_key_bit(&map, 11, 307, 99) == DM_BTN_X);
    assert(pad_map_key_bit(&map, 11, 308, 100) == DM_BTN_Y);

    // a pad whose key codes carry its print: the right-hand button (the one printed A) is called BUTTON_A
    assert(pad_map_key_bit(&map, 13, 0, 96) == DM_BTN_A);
    // a legend pad's scan codes are its letters: its printed A (the right-hand one) reports 304
    assert(pad_map_key_bit(&map, 13, 304, 0) == DM_BTN_A);
    assert(pad_map_key_bit(&map, 13, 305, 0) == DM_BTN_B);
    assert(pad_map_key_bit(&map, 13, 307, 0) == DM_BTN_X);
    assert(pad_map_key_bit(&map, 13, 308, 0) == DM_BTN_Y);
    assert(pad_map_key_bit(&map, 13, 314, 0) == DM_BTN_MINUS);   // the rest of the table is the usual one
    assert(pad_map_key_bit(&map, 13, 0, 97) == DM_BTN_B);

    // the player a device plays: the table says, a device the table does not know plays player 1
    assert(pad_map_player(&map, 3) == 1);
    assert(pad_map_player(&map, 7) == -1);   // set aside: it does nothing
    assert(pad_map_player(&map, 9) == 0);

    // the face buttons' flip: the table's, else the environment's (unset here)
    assert(pad_map_labels(&map, 3) == 1);
    assert(pad_map_labels(&map, 7) == 0);
    assert(pad_map_labels(&map, 9) == 0);

    // the calibration: the device's own, the default for the others
    assert(pad_map_deadzone(&map, 3) > 0.149f && pad_map_deadzone(&map, 3) < 0.151f);
    assert(pad_map_trigger(&map, 3) > 0.549f && pad_map_trigger(&map, 3) < 0.551f);
    assert(pad_map_deadzone(&map, 9) == PAD_DEFAULT_DEADZONE);
    assert(pad_map_trigger(&map, 9) == PAD_DEFAULT_TRIGGER);

    // an axis binding: the half of the axis, with its sign
    assert(pad_map_has_axis(&map, 3, PAD_AXIS_LTRIGGER) == 0);
    assert(pad_map_axis_bit(&map, 3, PAD_AXIS_LTRIGGER, 0.9f) == 0);
}

static void axes(void) {
    pad_map_t map;
    assert(pad_map_parse(&map, "v1\ndev 5 labels=0\nbind axis:17:+ zl\n") == 1);
    assert(pad_map_has_axis(&map, 5, PAD_AXIS_LTRIGGER) == 1);
    assert(pad_map_axis_bit(&map, 5, PAD_AXIS_LTRIGGER, 0.9f) == DM_BTN_ZL);
    assert(pad_map_axis_bit(&map, 5, PAD_AXIS_LTRIGGER, -0.9f) == 0);
    // the Z/RZ ids carry sources the same way ("axis:11:+"), and the player's binding on them
    // is the app-side capture's business: the table just keeps it
    assert(pad_map_parse(&map, "v1\ndev 6 labels=0\nbind axis:11:+ zl\nbind axis:14:+ zr\n") == 1);
    assert(pad_map_has_axis(&map, 6, PAD_AXIS_Z) == 1);
    assert(pad_map_has_axis(&map, 6, PAD_AXIS_RZ) == 1);
    assert(pad_map_axis_bit(&map, 6, PAD_AXIS_Z, 0.9f) == DM_BTN_ZL);
    assert(pad_map_axis_bit(&map, 6, PAD_AXIS_RZ, 0.9f) == DM_BTN_ZR);
}

static void roles(void) {
    pad_map_t map;
    // a device with no rows: the roles are off (the way it always played)
    assert(pad_map_parse(&map, "v1\ndev 1 labels=0\n") == 1);
    assert(pad_map_ztrig(&map, 1) == 0);
    assert(pad_map_rxstick(&map, 1) == 0);
    assert(pad_map_ztrig(&map, 99) == 0);   // a device the table does not know either
    assert(pad_map_rxstick(&map, 99) == 0);

    // the roles ride in the dev line; a line without them keeps them off
    assert(pad_map_parse(&map,
        "v1\n"
        "dev 2 labels=0 ztrig=1 rxstick=1\n"
        "dev 3 labels=0 ztrig=1\n"
        "dev 4 labels=0 tr=0.5\n") == 3);
    assert(pad_map_ztrig(&map, 2) == 1 && pad_map_rxstick(&map, 2) == 1);
    assert(pad_map_ztrig(&map, 3) == 1 && pad_map_rxstick(&map, 3) == 0);
    assert(pad_map_ztrig(&map, 4) == 0 && pad_map_rxstick(&map, 4) == 0);

    // the roles live beside the rest of the device's rows (the calibration reads back fine)
    assert(pad_map_trigger(&map, 4) > 0.49f && pad_map_trigger(&map, 4) < 0.51f);   // the line's own tr=0.5
    assert(pad_map_parse(&map, "v1\ndev 5 labels=0 tr=0.7 ztrig=1 rxstick=1\n") == 1);
    assert(pad_map_trigger(&map, 5) > 0.699f && pad_map_trigger(&map, 5) < 0.701f);
    assert(pad_map_ztrig(&map, 5) == 1 && pad_map_rxstick(&map, 5) == 1);
}

static void players(void) {
    pad_map_t map;
    // a player value the host cannot address plays player 1 (the front end's arrays are DM_PLAYERS long)
    assert(pad_map_parse(&map, "v1\ndev 3 labels=0 player=9\n") == 1);
    assert(pad_map_player(&map, 3) == 0);

    // the players a new table releases: the table before, the table after
    pad_map_t before, after;
    assert(pad_map_parse(&before, "v1\ndev 3 labels=0\ndev 7 labels=0 player=2\n") == 2);
    // the same table again: nothing was taken away
    assert(pad_map_parse(&after, "v1\ndev 3 labels=0\ndev 7 labels=0 player=2\n") == 2);
    assert(pad_map_release_mask(&before, &after) == 0);
    // device 3 moved to player 2 and device 7 was set aside: both players it left are released
    assert(pad_map_parse(&after, "v1\ndev 3 labels=0 player=1\ndev 7 labels=0 player=-1\n") == 2);
    assert(pad_map_release_mask(&before, &after) == ((1u << 0) | (1u << 1) | (1u << 2)));
    // a controller that went away (a Bluetooth drop) releases the player it played
    assert(pad_map_parse(&after, "v1\ndev 3 labels=0\n") == 1);
    assert(pad_map_release_mask(&before, &after) == (1u << 2));
    // a controller that only appeared holds nothing yet
    assert(pad_map_release_mask(&after, &before) == 0);
}

static void sticks(void) {
    pad_map_t map;
    // a device with its own right dead zone and both rest positions measured
    assert(pad_map_parse(&map, "v1\ndev 3 labels=0 dz=0.1 dzr=0.3 cl=0.04,-0.02 cr=-0.1,0.0\n") == 1);
    assert(pad_map_deadzone_stick(&map, 3, 0) > 0.099f && pad_map_deadzone_stick(&map, 3, 0) < 0.101f);
    assert(pad_map_deadzone_stick(&map, 3, 1) > 0.299f && pad_map_deadzone_stick(&map, 3, 1) < 0.301f);
    float x, y;
    assert(pad_map_center(&map, 3, 0, &x, &y) == 1 && x > 0.039f && x < 0.041f && y > -0.021f && y < -0.019f);
    assert(pad_map_center(&map, 3, 1, &x, &y) == 1 && x < -0.09f);

    // a device without dzr: the right stick shares the left one's dead zone
    assert(pad_map_parse(&map, "v1\ndev 4 labels=0 dz=0.2\n") == 1);
    assert(pad_map_deadzone_stick(&map, 4, 0) > 0.199f && pad_map_deadzone_stick(&map, 4, 0) < 0.201f);
    assert(pad_map_deadzone_stick(&map, 4, 1) > 0.199f && pad_map_deadzone_stick(&map, 4, 1) < 0.201f);
    // a device the table does not know: the defaults, and no rest position
    assert(pad_map_deadzone_stick(&map, 9, 0) == PAD_DEFAULT_DEADZONE);
    assert(pad_map_deadzone_stick(&map, 9, 1) == PAD_DEFAULT_DEADZONE);
    assert(pad_map_center(&map, 9, 0, &x, &y) == 0 && x == 0 && y == 0);

    // the stick's value: a radial dead zone that keeps the direction and starts at 0 at its edge
    float sx = 0, sy = 0;
    pad_map_stick(&sx, &sy, 0, 0, 0.2f);
    assert(sx == 0 && sy == 0);                       // at rest: nothing
    sx = 0.2f; sy = 0; pad_map_stick(&sx, &sy, 0, 0, 0.2f);
    assert(sx == 0 && sy == 0);                       // right at the edge: nothing yet (no jump to the width)
    sx = 0.6f; sy = 0; pad_map_stick(&sx, &sy, 0, 0, 0.2f);
    assert(sx > 0.499f && sx < 0.501f && sy == 0);    // half of what is left of the travel
    sx = 1; sy = 0; pad_map_stick(&sx, &sy, 0, 0, 0.2f);
    assert(sx > 0.999f && sx < 1.001f);               // the rim stays the rim
    sx = 0.5f; sy = 0.5f; pad_map_stick(&sx, &sy, 0, 0, 0.1f);   // a diagonal stays one
    assert(fabsf(sx - sy) < 1e-6f && sx > 0.4f && sx < 0.5f);
    // the measured rest position is taken off first
    sx = 0.1f; sy = 0.1f; pad_map_stick(&sx, &sy, 0.1f, 0.1f, 0.2f);
    assert(sx == 0 && sy == 0);

    // the trigger's own threshold rides in the table
    assert(pad_map_parse(&map, "v1\ndev 5 labels=0 tr=0.3\n") == 1);
    assert(pad_map_trigger(&map, 5) > 0.299f && pad_map_trigger(&map, 5) < 0.301f);
    assert(pad_map_trigger(&map, 6) == PAD_DEFAULT_TRIGGER);
}

static void broken(void) {
    pad_map_t map;
    // a broken table is a table with fewer entries, never a crash
    assert(pad_map_parse(&map, "v1\ndev notanumber\nbind\nbind scan:305 nosuchbutton\nunbind\n") >= 0);
    assert(pad_map_key_bit(&map, 0, 0, PAD_KEY_BUTTON_A) == DM_BTN_B);
}

int main(void) {
    defaults();
    table();
    axes();
    roles();
    players();
    sticks();
    broken();
    printf("pad_map ok\n");
    return 0;
}
'''


class PadMapTest(unittest.TestCase):
    """The mapping table the gamepad center pushes to the host."""

    def test_harness_builds_and_passes(self):
        if not host_cc.posix():
            self.skipTest('no C compiler here')
        with tempfile.TemporaryDirectory() as d:
            src = Path(d) / 'harness.c'
            src.write_text(HARNESS)
            exe = Path(d) / 'harness'
            build = subprocess.run(
                ['cc', '-std=gnu11', '-I', str(HDR.parent), '-I', str(DM), '-o', str(exe), str(src), '-lm'],
                capture_output=True, timeout=120)
            self.assertEqual(build.returncode, 0, build.stderr.decode('utf-8', 'replace'))
            run = subprocess.run([str(exe)], capture_output=True, timeout=60)
            self.assertEqual(run.returncode, 0, run.stderr.decode('utf-8', 'replace'))


if __name__ == '__main__':
    unittest.main()
