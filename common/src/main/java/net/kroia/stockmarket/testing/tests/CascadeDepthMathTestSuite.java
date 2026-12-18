package net.kroia.stockmarket.testing.tests;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.kroia.stockmarket.pluginsystem.plugins.CascadeDepthCalculator;
import net.kroia.stockmarket.pluginsystem.plugins.DefaultOrderbookVolumeDistributionPlugin.Settings;
import net.kroia.stockmarket.pluginsystem.plugins.CascadeDepthCalculator.Shape;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;

import java.util.Locale;

/**
 * SM-437: offline tests of the cascade depth shape ({@link CascadeDepthCalculator}): the drawing's distances, the
 * profile, the plateau height (area up to the cover limit = open interest), the sanitizing and the revision.
 */
public class CascadeDepthMathTestSuite extends TestSuite
{
    private static final double EPS = 1e-9;

    @Override
    public TestCategory getCategory() { return StockMarketTestCategories.CASCADE_DEPTH_MATH; }

    @Override
    public boolean needsGame() { return false; }

    @Override
    public void registerTests()
    {
        addTest("shape_defaultsMatchDrawing", this::test_shapeDefaults);
        addTest("weight_deadBandRampPlateauReserve", this::test_weight);
        addTest("density_areaToCoverEqualsOpenInterest", this::test_density);
        addTest("shape_sanitized_coverOnPlateau", this::test_sanitize);
        addTest("revision_bumpsOnRealChanges", this::test_revision);
        addTest("settingsCodec_oldPayloadDefaults_roundTrip", this::test_codec);
    }

    private static Shape defaults()
    {
        return CascadeDepthCalculator.shape(CascadeDepthCalculator.DEFAULT_COVER_PERCENT,
                CascadeDepthCalculator.DEFAULT_DEAD_BAND_PERCENT, CascadeDepthCalculator.DEFAULT_RAMP_PERCENT);
    }

    /** Dead band -10 % / +11.1 %, ramp to -20 % / +25 %, cover -50 % / +100 %, reserve to about -55.6 % / +125 %. */
    private TestResult test_shapeDefaults()
    {
        Shape s = defaults();
        if (Math.abs(Math.exp(-s.dead()) - 0.9) > EPS || Math.abs(Math.exp(s.dead()) - 1 / 0.9) > EPS) return fail("dead band " + s);
        if (Math.abs(Math.exp(-s.rampEnd()) - 0.8) > EPS || Math.abs(Math.exp(s.rampEnd()) - 1.25) > EPS) return fail("ramp end " + s);
        if (Math.abs(Math.exp(-s.limit()) - 0.5) > EPS || Math.abs(Math.exp(s.limit()) - 2) > EPS) return fail("cover limit " + s);
        if (Math.abs(Math.exp(s.outer()) - 2.25) > EPS) return fail("ramp down must end at +125 %, is " + Math.exp(s.outer()));
        return pass(String.format(Locale.ROOT, "down %.3f/%.3f/%.3f/%.3f, up %.3f/%.3f/%.3f/%.3f",
                Math.exp(-s.dead()), Math.exp(-s.rampEnd()), Math.exp(-s.limit()), Math.exp(-s.outer()),
                Math.exp(s.dead()), Math.exp(s.rampEnd()), Math.exp(s.limit()), Math.exp(s.outer())));
    }

    private TestResult test_weight()
    {
        Shape s = defaults();
        double mid = (s.dead() + s.rampEnd()) / 2;
        if (CascadeDepthCalculator.weight(0, s) != 0 || CascadeDepthCalculator.weight(s.dead() * 0.99, s) != 0)
            return fail("dead band must hold nothing");
        if (Math.abs(CascadeDepthCalculator.weight(mid, s) - 0.5) > 1e-9) return fail("mid ramp must be 0.5");
        if (CascadeDepthCalculator.weight(s.rampEnd(), s) != 1 || CascadeDepthCalculator.weight(s.limit(), s) != 1)
            return fail("plateau from the ramp end through the cover limit must be 1");
        double midDown = (s.limit() + s.outer()) / 2;
        if (Math.abs(CascadeDepthCalculator.weight(midDown, s) - 0.5) > 1e-9) return fail("mid reserve must be 0.5");
        if (CascadeDepthCalculator.weight(s.outer() * 1.01, s) != 0) return fail("beyond the reserve must be 0");
        if (CascadeDepthCalculator.weight(Double.NaN, s) != 0) return fail("NaN must be 0");
        return pass("0 / ramp / 1 / reserve / 0");
    }

    /** The plateau height makes the area up to the cover limit equal the larger open interest (about 1.9 x OI). */
    private TestResult test_density()
    {
        Shape s = defaults();
        double c = CascadeDepthCalculator.density(32_000, 4_500, s);
        double area = CascadeDepthCalculator.cumulative(s.limit(), c, s);
        if (Math.abs(area - 32_000) > 1e-6) return fail("area to the cover limit " + area + " != 32000");
        // midpoint integration of the profile agrees with the closed form
        int n = 100_000;
        double sum = 0, h = s.limit() / n;
        for (int i = 0; i < n; i++) sum += c * CascadeDepthCalculator.weight((i + 0.5) * h, s) * h;
        if (Math.abs(sum - 32_000) > 1) return fail("integrated area " + sum);
        if (Math.abs(c / 32_000 - 1.89) > 0.01) return fail("plateau should be about 1.89 x OI, is " + c / 32_000);
        double reserve = CascadeDepthCalculator.cumulative(10, c, s) - area;
        if (Math.abs(reserve - c * s.ramp() / 2) > 1e-6) return fail("reserve must be half a ramp of plateau, is " + reserve);
        if (CascadeDepthCalculator.density(0, 0, s) != 0 || CascadeDepthCalculator.density(Double.NaN, -5, s) != 0)
            return fail("no open interest must give no layer");
        if (CascadeDepthCalculator.density(100, 300, s) != CascadeDepthCalculator.density(300, 100, s))
            return fail("the larger side sizes both sides");
        return pass(String.format(Locale.ROOT, "plateau %.3f x OI, reserve %.0f items", c / 32_000, reserve));
    }

    /** Dead band + ramp past the cover limit: the ramp is cut so the cover limit stays on the plateau; NaN = default. */
    private TestResult test_sanitize()
    {
        Shape s = CascadeDepthCalculator.shape(30, 25, 20);
        if (s.rampEnd() > s.limit() + EPS) return fail("ramp ends past the cover limit: " + s);
        if (!(s.coverArea() > 0)) return fail("cover area must stay positive: " + s);
        Shape t = CascadeDepthCalculator.shape(500, -3, 0);
        if (Math.abs(Math.exp(-t.limit()) - 0.05) > EPS || t.dead() != 0 || !(t.ramp() > 0)) return fail("clamps: " + t);
        if (!CascadeDepthCalculator.shape(Float.NaN, Float.NaN, Float.NaN).equals(defaults())) return fail("NaN must be the defaults");
        return pass("cover in [1, 95] %, ramp cut at the cover limit, NaN -> defaults");
    }

    private TestResult test_revision()
    {
        CascadeDepthCalculator c = new CascadeDepthCalculator();
        Shape s = defaults();
        long r0 = c.getRevision();
        c.set(true, 100, 0, 0, s);
        if (c.getRevision() != r0) return fail("nothing changed, revision moved");
        c.set(true, 100, 1000, 0, s);
        long r1 = c.getRevision();
        if (r1 == r0 || !(c.getDensity() > 0)) return fail("a new layer must bump the revision");
        c.set(true, 120, 1005, 0, s);
        if (c.getRevision() != r1) return fail("0.5 % change and a centre move must not bump");
        c.set(true, 120, 1020, 0, s);
        long r2 = c.getRevision();
        if (r2 == r1) return fail("2 % change must bump");
        c.set(true, 120, 1020, 0, CascadeDepthCalculator.shape(40, 10, 10));
        long r3 = c.getRevision();
        if (r3 == r2) return fail("a shape change must bump");
        c.set(false, 120, 1020, 0, CascadeDepthCalculator.shape(40, 10, 10));
        if (c.getRevision() == r3 || c.getDensity() != 0) return fail("switching off must clear the layer and bump");
        c.set(true, 0, 1020, 0, s);
        if (c.getDensity() != 0) return fail("no centre price must give no layer");
        return pass("bumps on new layer, > 1 % change, shape change and off; not on small changes or centre moves");
    }

    /** The 4 cascade settings are appended to the volume plugin's settings: old payloads decode to the defaults. */
    private TestResult test_codec()
    {
        Settings custom = Settings.createDefault().withCascade(false, 40, 5, 8);
        ByteBuf buf = Unpooled.buffer();
        Settings.CODEC.encode(buf, custom);
        Settings back = Settings.CODEC.decode(buf.copy());
        if (!back.equals(custom)) { buf.release(); return fail("round trip " + back); }
        ByteBuf old = buf.copy(0, buf.readableBytes() - 13); // without boolean + 3 floats = the pre-SM-437 payload
        Settings fromOld = Settings.CODEC.decode(old);
        buf.release();
        old.release();
        if (fromOld.cascadeEnabled() != net.kroia.stockmarket.pluginsystem.plugins.DefaultOrderbookVolumeDistributionPlugin.DEFAULT_CASCADE_ENABLED
                || fromOld.cascadeCoverPercent() != CascadeDepthCalculator.DEFAULT_COVER_PERCENT
                || fromOld.cascadeDeadBandPercent() != CascadeDepthCalculator.DEFAULT_DEAD_BAND_PERCENT
                || fromOld.cascadeRampPercent() != CascadeDepthCalculator.DEFAULT_RAMP_PERCENT)
            return fail("old payload must give the cascade defaults: " + fromOld);
        if (fromOld.wallCap() != custom.wallCap()) return fail("old payload lost the wall cap");
        return pass("round trip ok, old payload -> cascade on, 50 / 10 / 10");
    }
}
