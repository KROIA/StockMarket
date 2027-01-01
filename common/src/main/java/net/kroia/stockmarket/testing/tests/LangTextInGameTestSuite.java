package net.kroia.stockmarket.testing.tests;

import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.pluginsystem.plugins.VolatilityPlugin;
import net.kroia.stockmarket.stockmarket.market.preset.DefaultPresets;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPresetCategory;
import net.kroia.stockmarket.testing.StockMarketTestCategories;
import net.kroia.stockmarket.util.NormalizedRandomPriceGenerator;
import net.kroia.testkit.TestCategory;
import net.kroia.testkit.TestResult;
import net.kroia.testkit.TestSuite;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.util.FormattedCharSequence;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystemAlreadyExistsException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * In-game checks of translated texts the user would otherwise read in each language by hand. Each test switches the
 * game language to the mod's shipped lang file and resolves the text through the same key / code path the screen uses:
 * <ul>
 *   <li>SM-372: the volatility plugin's Scale tooltip states the current random-walk model (checked against a
 *       simulation of {@link NormalizedRandomPriceGenerator} at the default scale).</li>
 *   <li>SM-373: preset category buttons ({@link MarketPresetCategory#displayName}) show the translated name.</li>
 *   <li>SM-374: the German "account frozen" order message says "eingefroren" (SM-553, R13), like BankSystem's freeze messages.</li>
 *   <li>SM-553: all four lang files have the same keys and placeholders; SM-552: the zh_cn command texts keep their
 *       argument order.</li>
 *   <li>SM-553: every lang key written as a string constant in the mod's classes exists in en_us.</li>
 * </ul>
 */
public class LangTextInGameTestSuite extends TestSuite {

    private static final List<String> LANGUAGES = List.of("en_us", "de_de", "de_ch", "zh_cn");
    private static final String SCALE_TOOLTIP = "gui.stockmarket.volatility_plugin.scale.tooltip";
    private static final String FROZEN_MESSAGE = "message.stockmarket.order_status.account_frozen";
    private static final Pattern LANG_KEY = Pattern.compile(
            "(?:(?:gui|message|commands)\\.stockmarket|(?:item|block)\\.stockmarket)\\.[\\w.\\-]+");
    /** Key beginnings the code completes at runtime; those ending in "." are recognised without being listed. */
    private static final Set<String> KEY_PREFIXES = Set.of("message.stockmarket.admin_broadcast.history_cleanup_");
    private static final Pattern PLACEHOLDER = Pattern.compile("%(?:\\d+\\$)?([sd])");

    @Override
    public TestCategory getCategory() {
        return StockMarketTestCategories.GUI;
    }

    @Override
    public void registerTests() {
        addTest("sm372_scale_tooltip_matches_random_walk", this::test_scaleTooltip);
        addTest("sm373_preset_category_buttons_translated", this::test_presetCategoryNames);
        addTest("sm374_german_frozen_order_message", this::test_frozenOrderMessage);
        addTest("sm553_lang_files_have_same_keys_and_placeholders", this::test_langParity);
        addTest("sm553_lang_keys_used_in_code_exist", this::test_usedKeysExist);
        addTest("mu218_german_texts_use_ss", this::test_germanUsesSs);
    }

    /**
     * SM-372: the tooltip claims, at the default scale 0.1: usually about +-3%, 90% within +-8%, practically never
     * beyond +-14%, about +-0.7% per hour. The simulated walk must bear that out, and every language must say it.
     */
    private TestResult test_scaleTooltip() {
        float scale = VolatilityPlugin.Settings.createDefault().volatilityScale();
        TestResult r = assertEquals("default scale the tooltip describes", 0.1f, scale);
        if (!r.passed()) return r;

        // 32 seeded walks, 2 years of hourly samples each after a 15-day warm-up (the slowest trend has tau 60 h).
        int walks = 32, hours = 2 * 365 * 24;
        double[] deviations = new double[walks * hours];
        double[] hourlyChanges = new double[walks * hours];
        Random seeds = new Random(372L);
        int n = 0;
        for (int walk = 0; walk < walks; walk++) {
            NormalizedRandomPriceGenerator generator = new NormalizedRandomPriceGenerator(new Random(seeds.nextLong()));
            for (int hour = 0; hour < 15 * 24; hour++) generator.step(3_600_000L);
            double previous = generator.getCurrentValue() * scale;
            for (int hour = 0; hour < hours; hour++, n++) {
                double deviation = generator.step(3_600_000L) * scale;
                deviations[n] = Math.abs(deviation);
                hourlyChanges[n] = Math.abs(deviation - previous);
                previous = deviation;
            }
        }
        Arrays.sort(deviations);
        Arrays.sort(hourlyChanges);
        double median = 100 * deviations[n / 2];
        double p90 = 100 * deviations[n * 9 / 10];
        double beyond14 = 100.0 * Arrays.stream(deviations).filter(d -> d > 0.14).count() / n;
        double hourly = 100 * hourlyChanges[n / 2];
        String stats = String.format(Locale.ROOT, "median %.1f%%, p90 %.1f%%, beyond 14%%: %.2f%% of the time, hourly %.1f%%",
                median, p90, beyond14, hourly);
        r = assertTrue("simulated walk fits 'about +-3%, 90% within +-8%, practically never beyond +-14%, about +-0.7% per hour': "
                + stats, median >= 2.8 && median <= 3.8 && p90 >= 7 && p90 <= 8.3 && beyond14 < 1 && hourly >= 0.5 && hourly <= 1);
        if (!r.passed()) return r;

        for (String lang : LANGUAGES) {
            String tooltip = withLanguage(lang, () -> Component.translatable(SCALE_TOOLTIP).getString());
            for (String number : List.of("+-3%", "+-8%", "+-14%", "+-0.7%", "0.1")) {
                r = assertTrue(lang + " Scale tooltip says " + number + ": " + tooltip, tooltip.contains(number));
                if (!r.passed()) return r;
            }
            for (String old : List.of("+-4%", "+-12%", "+-26%")) {
                r = assertFalse(lang + " Scale tooltip still has the old " + old + ": " + tooltip, tooltip.contains(old));
                if (!r.passed()) return r;
            }
        }
        return pass("Scale tooltip matches the walk in " + LANGUAGES.size() + " languages (" + stats + ")");
    }

    /**
     * SM-373: under each language every shipped preset category shows the lang file's name on its button
     * (PresetEditorTab and CreateMarketTab label the buttons with {@link MarketPresetCategory#displayName}).
     */
    private TestResult test_presetCategoryNames() {
        List<String> categories = DefaultPresets.generate(null).stream().map(MarketPresetCategory::getCategory).toList();
        // The running master's preset files carry the same category ids (a slave gets them from the master).
        StockMarketModBackend.ServerInstances backend = StockMarketModBackend.getServerInstances();
        if (backend != null && backend.PRESET_MANAGER != null && !backend.PRESET_MANAGER.getCategories().isEmpty()) {
            Set<String> live = backend.PRESET_MANAGER.getCategories().stream()
                    .map(MarketPresetCategory::getCategory).collect(Collectors.toSet());
            for (String category : categories) {
                TestResult r = assertTrue("the server's presets have the shipped category " + category, live.contains(category));
                if (!r.passed()) return r;
            }
        }
        for (String lang : LANGUAGES) {
            Map<String, String> texts = langTexts(lang);
            List<String> wrong = withLanguage(lang, () -> categories.stream()
                    .filter(c -> !shownName(c).equals(
                            texts.get("gui.stockmarket.preset_category." + c.toLowerCase(Locale.ROOT))))
                    .toList());
            TestResult r = assertTrue(lang + " category buttons not showing their translation: " + wrong, wrong.isEmpty());
            if (!r.passed()) return r;
        }
        TestResult r = assertEquals("German button of category Ore", "Erz",
                withLanguage("de_de", () -> shownName("Ore")));
        if (!r.passed()) return r;
        List<String> untranslated = withLanguage("zh_cn", () -> categories.stream()
                .filter(c -> shownName(c).equals(c)).toList());
        r = assertTrue("zh_cn buttons still showing the English id: " + untranslated, untranslated.isEmpty());
        if (!r.passed()) return r;
        return pass(categories.size() + " category buttons translated in " + LANGUAGES.size() + " languages");
    }

    /** Button text of a category without translated names of its own: the lang file's, else the stored name. */
    private static String shownName(String category) {
        return new MarketPresetCategory(category, List.of()).displayName(null);
    }

    /** SM-374/SM-553: the order rejected on a frozen account reads "eingefroren" (de_de) / "gsperrt" (de_ch). */
    private TestResult test_frozenOrderMessage() {
        String german = withLanguage("de_de", () -> Component.translatable(FROZEN_MESSAGE).getString());
        TestResult r = assertTrue("de_de message says 'eingefroren', not 'gesperrt': " + german,
                german.contains("eingefroren") && !german.contains("gesperrt"));
        if (!r.passed()) return r;
        String swiss = withLanguage("de_ch", () -> Component.translatable(FROZEN_MESSAGE).getString());
        r = assertTrue("de_ch message says 'gsperrt', not 'igfrore': " + swiss,
                swiss.contains("gsperrt") && !swiss.contains("igfrore"));
        if (!r.passed()) return r;
        return pass("de_de: " + german + " / de_ch: " + swiss);
    }

    /** SM-553: same keys and same %s placeholders in every lang file; SM-552: zh_cn argument order. */
    private TestResult test_langParity() {
        Map<String, String> english = langFile("en_us");
        for (String lang : LANGUAGES) {
            Map<String, String> texts = langFile(lang);
            Set<String> diff = new HashSet<>(english.keySet());
            diff.addAll(texts.keySet());
            diff.removeIf(key -> english.containsKey(key) && texts.containsKey(key));
            TestResult r = assertTrue(lang + " keys differ from en_us: " + diff, diff.isEmpty());
            if (!r.passed()) return r;
            List<String> wrong = english.keySet().stream()
                    .filter(key -> !placeholders(english.get(key)).equals(placeholders(texts.get(key))))
                    .toList();
            r = assertTrue(lang + " placeholders differ from en_us: " + wrong, wrong.isEmpty());
            if (!r.passed()) return r;
        }
        for (String key : List.of("message.stockmarket.command_preset_add_duplicate",
                "message.stockmarket.command_async_result_failure")) {
            String text = withLanguage("zh_cn", () -> Component.translatable(key, "first", "second").getString());
            TestResult r = assertTrue("zh_cn " + key + " names the second argument first: " + text,
                    text.indexOf("second") >= 0 && text.indexOf("second") < text.indexOf("first"));
            if (!r.passed()) return r;
        }
        return pass(english.size() + " keys alike in " + LANGUAGES.size() + " languages");
    }

    /** MU-218: German texts are written with "ss", never with a sharp s. */
    private TestResult test_germanUsesSs() {
        List<String> wrong = langFile("de_de").entrySet().stream()
                .filter(e -> e.getValue().contains("\u00df")).map(Map.Entry::getKey).sorted().toList();
        return assertTrue(wrong.size() + " de_de texts with a sharp s instead of ss: " + wrong, wrong.isEmpty());
    }

    /**
     * SM-553: a key that is removed or misspelled shows up raw on screen. javac folds PREFIX + "x" into one string
     * constant, so the class files hold the whole key. Keys built at runtime (e.g. tr(name)) are not covered.
     */
    private TestResult test_usedKeysExist() {
        Map<String, String> english = langFile("en_us");
        Map<String, String> used = new TreeMap<>();
        try {
            URI uri = StockMarketMod.class.getResource("StockMarketMod.class").toURI();
            FileSystem opened = null;
            if ("jar".equals(uri.getScheme())) {
                try {
                    opened = FileSystems.newFileSystem(uri, Map.of());
                } catch (FileSystemAlreadyExistsException ignored) {
                    // someone else holds the jar open; Path.of below uses that one
                }
            }
            try (FileSystem jar = opened) {
                Path root = Path.of(uri).getParent();
                try (Stream<Path> files = Files.walk(root)) {
                    for (Path file : files.toList()) {
                        String name = root.relativize(file).toString().replace('\\', '/');
                        if (!name.endsWith(".class") || name.startsWith("testing/")) continue;
                        for (String constant : stringConstants(file)) {
                            if (LANG_KEY.matcher(constant).matches()) used.put(constant, name);
                        }
                    }
                }
            }
        } catch (IOException | URISyntaxException e) {
            return fail("cannot read the mod's classes: " + e);
        }
        TestResult r = assertTrue("scan found the mod's keys, only " + used.size(), used.size() > 300);
        if (!r.passed()) return r;
        used.keySet().removeIf(key -> english.containsKey(key) || key.endsWith(".") || KEY_PREFIXES.contains(key));
        r = assertTrue("keys used in code but missing in en_us: " + used, used.isEmpty());
        if (!r.passed()) return r;
        return pass("all lang keys in the mod's classes exist");
    }

    /** @return the string constants of a class file's constant pool (JVMS 4.4) */
    private static List<String> stringConstants(Path classFile) throws IOException {
        try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(classFile)))) {
            in.skipNBytes(8); // magic, version
            int count = in.readUnsignedShort();
            String[] utf8 = new String[count];
            List<Integer> strings = new ArrayList<>();
            for (int i = 1; i < count; i++) {
                int tag = in.readUnsignedByte();
                switch (tag) {
                    case 1 -> utf8[i] = in.readUTF();
                    case 8 -> strings.add(in.readUnsignedShort());
                    case 7, 16, 19, 20 -> in.skipNBytes(2);
                    case 15 -> in.skipNBytes(3);
                    case 5, 6 -> {
                        in.skipNBytes(8);
                        i++; // long and double take two slots
                    }
                    default -> in.skipNBytes(4);
                }
            }
            return strings.stream().map(i -> utf8[i]).toList();
        }
    }

    /** @return the sorted format placeholders of {@code text}, without position numbers */
    private static List<String> placeholders(String text) {
        return PLACEHOLDER.matcher(text).results().map(m -> m.group(1)).sorted().toList();
    }

    /** @return the texts of one shipped lang file alone, without the en_us fallback */
    private static Map<String, String> langFile(String lang) {
        Map<String, String> texts = new HashMap<>();
        try (InputStream in = LangTextInGameTestSuite.class.getResourceAsStream("/assets/stockmarket/lang/" + lang + ".json")) {
            if (in == null) throw new IllegalStateException("missing lang file " + lang + ".json");
            Language.loadFromJson(in, texts::put);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return texts;
    }

    /**
     * Runs {@code check} with {@code lang} as the active game language, built like the client builds it after a
     * language switch: the mod's en_us texts first, the chosen language on top. Keys outside the mod fall back to the
     * previous language, so other text stays readable meanwhile (in single player the client shares this instance).
     * Restores the previous language afterwards.
     *
     * @param lang  a shipped lang file name, e.g. {@code de_de}
     * @param check the code that resolves the texts
     * @return what {@code check} returned
     */
    static <T> T withLanguage(String lang, Supplier<T> check) {
        Map<String, String> texts = langTexts(lang);
        Language previous = Language.getInstance();
        Language.inject(new Language() {
            @Override
            public String getOrDefault(String key, String fallback) {
                String text = texts.get(key);
                return text != null ? text : previous.getOrDefault(key, fallback);
            }

            @Override
            public boolean has(String key) {
                return texts.containsKey(key) || previous.has(key);
            }

            @Override
            public boolean isDefaultRightToLeft() {
                return previous.isDefaultRightToLeft();
            }

            @Override
            public FormattedCharSequence getVisualOrder(FormattedText text) {
                return previous.getVisualOrder(text);
            }
        });
        try {
            return check.get();
        } finally {
            Language.inject(previous);
        }
    }

    /**
     * @param lang a shipped lang file name
     * @return the mod's en_us texts overlaid with {@code lang}'s, read from the mod jar with the game's own JSON loader
     */
    private static Map<String, String> langTexts(String lang) {
        Map<String, String> texts = new HashMap<>();
        texts.putAll(langFile("en_us"));
        texts.putAll(langFile(lang));
        return texts;
    }
}
