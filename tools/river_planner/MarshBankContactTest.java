package com.github.xandergos.terraindiffusionmc.compat.streams;

/** Streams' transverse shelf at a pond, with the flow parallel to its shore. */
public final class MarshBankContactTest {
    public static void main(String[] args) {
        MarshBankContact.Levels pond = (x, z) -> x >= 0 ? 70 : 0;
        assert MarshBankContact.find(-2, -146, 69, 66, 1.1, 0, 1, pond)
                .equals(new MarshBankContact.Contact(69, 2));
        assert MarshBankContact.find(-2, -146, 69, 66, 1.1, 0, -1, pond)
                .equals(new MarshBankContact.Contact(69, 2));
        assert MarshBankContact.find(-2, -146, 69, 66, 1.1, 1, 0, pond) == null;
        assert MarshBankContact.find(-6, -146, 69, 66, 1.1, 0, 1, pond) == null;
        assert MarshBankContact.find(-2, -146, 69, 63, 1.1, 0, 1, pond) == null;
        assert MarshBankContact.find(-2, -146, 69, 66, 1.1, 0, 1,
                (x, z) -> x == 0 && z == -146 ? 70 : 0) == null;
        assert MarshBankContact.find(0, -146, 70, 67, 1.1, 0, 1,
                (x, z) -> x < -1 ? 70 : x > 1 ? 71 : 0) == null;
        MarshBankContact.Levels mouth = (x, z) -> z >= 0 && Math.abs(x) <= 2 ? 69 : 0;
        assert MarshBankContact.mouth(0, -2, 68, 1.1, 0, 1, mouth)
                .equals(new MarshBankContact.Mouth(68, 2));
        // Saved screenshot-4 geometry: a shallow native reach at Y70 enters a
        // broad planned Y68 pond. Two successive fringe rows must taper 69->68.
        MarshBankContact.Levels lowPond = (x, z) -> z >= 0 && Math.abs(x) <= 2 ? 69 : 0;
        MarshBankContact.Mouth twoAway = MarshBankContact.mouth(0, -2, 70, 1.1, 0, 1, lowPond);
        MarshBankContact.Mouth oneAway = MarshBankContact.mouth(0, -1, 70, 1.1, 0, 1, lowPond);
        assert twoAway.equals(new MarshBankContact.Mouth(68, 2)) && twoAway.wedgeSurface(70) == 69;
        assert oneAway.equals(new MarshBankContact.Mouth(68, 1)) && oneAway.wedgeSurface(70) == 68;
        assert MarshBankContact.allowsMouthWedge(twoAway, 69, 70, 68, 70, 1.1, 2.0,
                false, false);
        // Follow-up native capture, #4 at x901,z-34: non-channel corridor,
        // water/bed 70/69, ground 70, distance 1.5 and half-width .873916.
        // The neighbouring network datum is 68, so it must not veto this
        // otherwise shallow, descending four-cell mouth.
        MarshBankContact.Mouth savedFourCellMouth = new MarshBankContact.Mouth(68, 4);
        assert savedFourCellMouth.wedgeSurface(70) == 69;
        assert MarshBankContact.allowsMouthWedge(savedFourCellMouth, 70, 70, 69, 68,
                .8739163765428934, 1.5, false, false);
        // Dry raster of screenshot-4's final approach: the existing two-cell
        // stream at X901..907 reaches the planned sheet at X908.  Each pair is
        // a normal-side candidate from the native corridor, at 1.8 (inner) or
        // 2.6 (outer) cells from its 0.871 half-width centreline.  The fan is
        // four cells wide over its first three columns and six over the last
        // four. This breaks the old eleven-column ruler-straight mouth without
        // turning the long parallel bank into a channel.
        MarshBankContact.Mouth[] approach = {
                MarshBankContact.mouth(0, 1, 70, .871, 1, 0, (x, z) -> x >= 7 && Math.abs(z) <= 3 ? 69 : 0),
                MarshBankContact.mouth(0, 1, 70, .871, 1, 0, (x, z) -> x >= 6 && Math.abs(z) <= 3 ? 69 : 0),
                MarshBankContact.mouth(0, 1, 70, .871, 1, 0, (x, z) -> x >= 5 && Math.abs(z) <= 3 ? 69 : 0),
                MarshBankContact.mouth(0, 1, 70, .871, 1, 0, (x, z) -> x >= 4 && Math.abs(z) <= 3 ? 69 : 0),
                MarshBankContact.mouth(0, 1, 70, .871, 1, 0, (x, z) -> x >= 3 && Math.abs(z) <= 3 ? 69 : 0),
                MarshBankContact.mouth(0, 1, 70, .871, 1, 0, (x, z) -> x >= 2 && Math.abs(z) <= 3 ? 69 : 0),
                MarshBankContact.mouth(0, 1, 70, .871, 1, 0, (x, z) -> x >= 1 && Math.abs(z) <= 3 ? 69 : 0)};
        int[] expectedWidths = {4, 4, 4, 6, 6, 6, 6};
        for (int i = 0; i < approach.length; i++) {
            int promotedSides = 0;
            for (double normalDistance : new double[] {1.8, 2.6})
                if (MarshBankContact.allowsMouthWedge(approach[i], approach[i].wedgeSurface(70), 70, 68, 70,
                        .871, normalDistance, false, false)) promotedSides++;
            if (2 + 2 * promotedSides != expectedWidths[i])
                throw new AssertionError("screenshot-4 mouth column " + i + " expected "
                        + expectedWidths[i] + " got " + (2 + 2 * promotedSides));
        }
        assert MarshBankContact.mouth(0, -2, 68, 1.1, 0, -1, mouth)
                .equals(new MarshBankContact.Mouth(68, 2));
        assert MarshBankContact.mouth(0, 0, 68, 1.1, 0, 1,
                (x, z) -> Math.abs(z) >= 2 ? 69 : 0) == null;
        // A parallel shore is not a directed mouth.
        assert MarshBankContact.mouth(-2, 0, 68, 1.1, 1, 0, mouth) == null;
        // A point, thin arm, or foreign plane cannot create a flare.
        assert MarshBankContact.mouth(0, -2, 68, 1.1, 0, 1,
                (x, z) -> x == 0 && z >= 0 ? 69 : 0) == null;
        assert MarshBankContact.mouth(0, -2, 68, 1.1, 0, 1,
                (x, z) -> z >= 0 && Math.abs(x) <= 2 ? (z == 0 ? 70 : 69) : 0) == null;
        // The first pond cell can be an uneven bank contour, provided a full
        // same-level cross-section starts immediately inside it.
        assert MarshBankContact.mouth(0, -2, 70, 1.1, 0, 1,
                (x, z) -> z >= 0 && (z > 0 || x == 0) && Math.abs(x) <= 2 ? 69 : 0)
                .equals(new MarshBankContact.Mouth(68, 2));
        assert MarshBankContact.mouth(0, -9, 68, 1.1, 0, 1, mouth) == null;
        MarshBankContact.Mouth close = new MarshBankContact.Mouth(68, 1);
        assert MarshBankContact.allowsMouthWedge(close, 69, 68, 67, 68, 1.1, 1.8,
                false, false);
        assert !MarshBankContact.allowsMouthWedge(close, 69, 68, 65, 68, 1.1, 1.8,
                false, false); // deep floor
        assert MarshBankContact.allowsMouthWedge(close, 69, 68, 67, 61.5, 1.1, 1.8,
                false, false); // continuous network grade may differ from integer water
        assert !MarshBankContact.allowsMouthWedge(close, 69, 68, 67, Double.NaN, 1.1, 1.8,
                false, false); // unsupported plan field
        assert !MarshBankContact.allowsMouthWedge(close, 72, 68, 67, 68, 1.1, 1.8,
                false, false); // high bank
        assert !MarshBankContact.allowsMouthWedge(close, 69, 68, 67, 68, 1.1, 3.1,
                false, false); // width cap
        MarshBankContact.Mouth far = new MarshBankContact.Mouth(68, 9);
        assert !MarshBankContact.allowsMouthWedge(far, 69, 68, 67, 68, 1.1, 1.5,
                false, false); // wedge must taper before the pond
        assert !MarshBankContact.allowsMouthWedge(close, 69, 68, 67, 68, 1.1, 1.8,
                true, false); // protected source plans
        assert !MarshBankContact.allowsMouthWedge(close, 69, 68, 67, 68, 1.1, 1.8,
                false, true); // protected terminal plans
        System.out.println("MarshBankContactTest: PASS");
    }
}
