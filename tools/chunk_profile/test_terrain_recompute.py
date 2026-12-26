from unittest import TestCase

from terrain_recompute import DECODER_STAGE, phase_change, totals


def snapshot(windows, repeats=0, generation=1, drops=0):
    return {
        "requestTelemetry": {"enabled": True, "historyComplete": True, "sameKindRepeat": {"count": repeats}},
        "windowTelemetry": {} if windows is None else {
            DECODER_STAGE: {"computedWindows": windows, "recomputedWindows": repeats,
                            "historyGeneration": generation, "historyDrops": drops},
        },
    }


class TerrainRecomputeTest(TestCase):
    def test_phase_changes_exclude_startup_recomputes(self):
        before = snapshot(12, 5)
        after = snapshot(15, 6)
        self.assertEqual(5, totals(before)["decoder_repeats"])
        self.assertEqual(1, phase_change(before, after)["decoder_repeats"])
        self.assertEqual(1, phase_change(before, after)["tile_repeats"])
        self.assertEqual(6, totals(after)["decoder_repeats"])

    def test_first_window_count_is_available_but_disabled_telemetry_is_not_zero(self):
        after = snapshot(5)
        self.assertEqual(5, phase_change(snapshot(None), after)["decoder_windows"])
        self.assertIsNone(totals({})["decoder_repeats"])
        self.assertIsNone(totals({})["tile_repeats"])
        self.assertIsNone(phase_change({}, after)["decoder_windows"])
        self.assertIsNone(phase_change({}, after)["tile_repeats"])

    def test_reset_and_dropped_history_are_reported(self):
        before = snapshot(12, 3)
        reset = phase_change(before, snapshot(4, 0, generation=2))
        self.assertIsNone(reset["decoder_repeats"])
        self.assertIsNone(reset["tile_repeats"])
        self.assertTrue(reset["decoder_history_reset"])
        incomplete = phase_change(before, snapshot(14, 4, drops=1))
        self.assertEqual(1, incomplete["decoder_repeats"])
        self.assertFalse(incomplete["decoder_history_complete"])
