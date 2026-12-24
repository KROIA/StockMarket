package net.kroia.stockmarket.stockmarket.market.preset;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;

import java.util.ArrayList;
import java.util.List;

/**
 * SM-465 (design I24, I25): a preset index, the template of the "Create Index" tab. Stored as one JSON file per preset
 * in the {@code indices} sub folder of the market presets (see {@link IndexPresetManager}). Items are registry names
 * ({@code minecraft:iron_ingot}), not item numbers, so a preset works on every server; the editor resolves them to the
 * server's markets.
 * <p>
 * Plain mutable class with public fields so Gson can read and write it.
 */
public class IndexPreset {

    /** One leg of a preset: an item and a signed whole-number quantity (negative = short). */
    public static class Leg {
        /** Registry name of the item. */
        public String item = "";
        /** Quantity, not 0. */
        public int quantity = 1;
        /**
         * SM-506: the editor's include checkbox. A missing field (templates saved before SM-506) loads as true because
         * Gson keeps this initializer.
         */
        public boolean enabled = true;
        /**
         * SM-506: the full item stack as JSON (registry codec) when the item has components that matter (enchanted
         * books, potions ...); empty = the plain item named by {@link #item}.
         */
        public String stack = "";

        public Leg() {}
        public Leg(String item, int quantity) { this.item = item; this.quantity = quantity; }
    }

    /** Unique template name (also the file name, after cleaning). */
    public String name = "";
    /** Icon data in the format of {@code IndexIcons}; empty = plain white square. */
    public String icon = "";
    /** The preset's leverage list; empty = take the global default when the preset is loaded into the editor. */
    public List<Integer> leverages = new ArrayList<>();
    /** The legs; unticked legs of an editor are saved too, the editor keeps its include flags itself. */
    public List<Leg> legs = new ArrayList<>();
    /**
     * SM-523: mod ids that must all be loaded or the preset is not listed; empty (also in files without the field) =
     * always listed. Only in the file, not sent to clients: {@link IndexPresetManager#save} keeps it.
     */
    public List<String> requiredMods = new ArrayList<>();

    public IndexPreset() {}

    public IndexPreset(String name, String icon, List<Leg> legs) {
        this.name = name;
        this.icon = icon;
        this.legs = new ArrayList<>(legs);
    }

    /** Network form (admin screens only). */
    public static final StreamCodec<RegistryFriendlyByteBuf, IndexPreset> STREAM_CODEC = StreamCodec.of(
            (buf, p) -> {
                buf.writeUtf(p.name, 64);
                buf.writeUtf(p.icon, 2048);
                buf.writeVarInt(p.leverages.size());
                for (int l : p.leverages) buf.writeVarInt(l);
                buf.writeVarInt(p.legs.size());
                for (Leg l : p.legs) { buf.writeUtf(l.item, 256); buf.writeVarInt(l.quantity); buf.writeBoolean(l.enabled); buf.writeUtf(l.stack, 8192); }
            },
            buf -> {
                IndexPreset p = new IndexPreset();
                p.name = buf.readUtf(64);
                p.icon = buf.readUtf(2048);
                int n = buf.readVarInt();
                for (int i = 0; i < n; i++) p.leverages.add(buf.readVarInt());
                int m = buf.readVarInt();
                for (int i = 0; i < m; i++) { Leg l = new Leg(buf.readUtf(256), buf.readVarInt()); l.enabled = buf.readBoolean(); l.stack = buf.readUtf(8192); p.legs.add(l); }
                return p;
            });
}
