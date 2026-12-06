package dev.grach.mobstack;

import com.mojang.blaze3d.vertex.PoseStack;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.level.gamerules.GameRules;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Properties;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Shows "[mini mob] ×N" above mobs of one type packed into one spot; orange at the cramming limit, red above it. */
public final class MobStack implements ClientModInitializer {
    static final int MIN_COUNT = 2;
    static final double RANGE_SQ = 48 * 48;
    static final int SCAN_EVERY = 10;        // ticks
    static final float PX = 0.025f;          // one text pixel in blocks (as vanilla name tags)
    static final float ICON_PX = 11, GAP_PX = 2;
    static final float FLAT = 0.02f;         // depth squash -> the model reads as a 2D sprite
    static final float ICON_YAW = -35;       // 3/4 view, turned to the number

    /** Everything heavy is prepared once per scan; rendering only positions it. */
    static final class Pile {
        final Mob[] mobs;
        EntityRenderState icon;
        float iconH, iconScale;
        FormattedCharSequence text;
        int textW, bg, count;
        Pile(Mob[] mobs) { this.mobs = mobs; }
    }

    private static List<Pile> piles = List.of();
    private static int tick, cramLimit = 24;

    @Override
    public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            if (mc.level == null || mc.player == null) { piles = List.of(); return; }
            if (++tick % SCAN_EVERY == 0) piles = scan(mc);
        });
        LevelRenderEvents.COLLECT_SUBMITS.register(MobStack::render);
        ClientCommandRegistrationCallback.EVENT.register((d, reg) -> d.register(
                ClientCommands.literal("mobstack").then(ClientCommands.literal("limit")
                        .executes(c -> { say(c.getSource(), "Лимит толкучки: " + cramLimit + (Minecraft.getInstance().getSingleplayerServer() == null ? " (для этого сервера)" : " (из правил мира)")); return 1; })
                        .then(ClientCommands.argument("n", IntegerArgumentType.integer(0, 1000)).executes(c -> {
                            int n = IntegerArgumentType.getInteger(c, "n");
                            String key = serverKey(Minecraft.getInstance());
                            if (key == null) { say(c.getSource(), "В одиночке лимит берётся из /gamerule maxEntityCramming"); return 0; }
                            CONFIG.setProperty(key, Integer.toString(n));
                            saveConfig();
                            cramLimit = n;
                            say(c.getSource(), "Лимит для " + key + ": " + n);
                            return 1;
                        })))));
        loadConfig();
    }

    // ---------------------------------------------------------------- config (limit per server)

    private static final Properties CONFIG = new Properties();
    private static final Path CONFIG_FILE = FabricLoader.getInstance().getConfigDir().resolve("mobstack.properties");

    private static void loadConfig() {
        try (var in = Files.newInputStream(CONFIG_FILE)) { CONFIG.load(in); } catch (Exception ignored) {}
    }

    private static void saveConfig() {
        try (var out = Files.newOutputStream(CONFIG_FILE)) { CONFIG.store(out, "MobStack: maxEntityCramming per server"); } catch (Exception ignored) {}
    }

    private static String serverKey(Minecraft mc) {
        var sd = mc.getCurrentServer();
        return mc.getSingleplayerServer() != null || sd == null ? null : sd.ip.toLowerCase(java.util.Locale.ROOT);
    }

    private static void say(FabricClientCommandSource src, String msg) {
        src.sendFeedback(Component.literal("[MobStack] ").withStyle(ChatFormatting.GOLD).append(Component.literal(msg).withStyle(ChatFormatting.WHITE)));
    }

    // ---------------------------------------------------------------- scan

    static List<Pile> scan(Minecraft mc) {
        cramLimit = readCramLimit(mc);
        // type -> block -> mobs in that block: mobs in one block are always one pile
        Map<EntityType<?>, Long2ObjectOpenHashMap<List<Mob>>> cells = new IdentityHashMap<>();
        for (Entity e : mc.level.entitiesForRendering()) {
            if (!(e instanceof Mob m) || !m.isAlive() || m.isPassenger() || m.distanceToSqr(mc.player) > RANGE_SQ) continue;
            cells.computeIfAbsent(m.getType(), k -> new Long2ObjectOpenHashMap<>())
                    .computeIfAbsent(m.blockPosition().asLong(), k -> new ArrayList<>(4)).add(m);
        }
        List<Pile> out = new ArrayList<>();
        for (Long2ObjectOpenHashMap<List<Mob>> grid : cells.values()) {
            if (grid.size() == 1 && grid.values().iterator().next().size() < MIN_COUNT) continue;
            // union neighbouring blocks only if mobs actually overlap across the border
            Long2ObjectOpenHashMap<long[]> parent = new Long2ObjectOpenHashMap<>();
            for (long k : grid.keySet()) parent.put(k, new long[]{k});
            for (var en : grid.long2ObjectEntrySet()) {
                long k = en.getLongKey();
                int x = BlockPos.getX(k), y = BlockPos.getY(k), z = BlockPos.getZ(k);
                for (int dx = 0; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz <= 0) continue;            // each neighbour pair once
                    long nk = BlockPos.asLong(x + dx, y, z + dz);
                    List<Mob> other = grid.get(nk);
                    if (other != null && overlaps(en.getValue(), other)) union(parent, k, nk);
                }
            }
            Long2ObjectOpenHashMap<List<Mob>> groups = new Long2ObjectOpenHashMap<>();
            for (var en : grid.long2ObjectEntrySet())
                groups.computeIfAbsent(find(parent, en.getLongKey()), k -> new ArrayList<>()).addAll(en.getValue());
            for (List<Mob> g : groups.values())
                if (g.size() >= MIN_COUNT) out.add(prepare(mc, g));
        }
        return out;
    }

    private static boolean overlaps(List<Mob> a, List<Mob> b) {
        for (Mob m : a) {
            double r = Math.max(0.3, m.getBbWidth() * 0.5);
            for (Mob o : b) {
                double dx = m.getX() - o.getX(), dz = m.getZ() - o.getZ();
                if (dx * dx + dz * dz < r * r) return true;
            }
        }
        return false;
    }

    private static long find(Long2ObjectOpenHashMap<long[]> p, long k) {
        long[] c = p.get(k);
        while (c[0] != k) { k = c[0]; c = p.get(k); }
        return k;
    }

    private static void union(Long2ObjectOpenHashMap<long[]> p, long a, long b) {
        long ra = find(p, a), rb = find(p, b);
        if (ra != rb) p.get(ra)[0] = rb;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Pile prepare(Minecraft mc, List<Mob> g) {
        Mob leader = g.get(0);
        for (Mob m : g) if (!m.isBaby()) { leader = m; break; }     // adult as the icon
        Pile p = new Pile(g.toArray(new Mob[0]));

        // icon: own render state (never the one the real mob uses), frozen pose
        EntityRenderer r = mc.getEntityRenderDispatcher().getRenderer(leader);
        EntityRenderState st = r.createRenderState();
        r.extractRenderState(leader, st, 1f);
        st.nameTag = null;
        st.scoreText = null;
        st.leashStates = null;
        st.shadowPieces.clear();
        st.shadowRadius = 0;
        st.displayFireAnimation = false;
        st.outlineColor = EntityRenderState.NO_OUTLINE;
        st.lightCoords = LightCoordsUtil.FULL_BRIGHT;
        st.passengerOffset = null;
        if (st instanceof LivingEntityRenderState l) {
            l.bodyRot = ICON_YAW;
            l.yRot = 0;
            l.xRot = 0;
            l.walkAnimationSpeed = 0;
            l.deathTime = 0;
            l.hasRedOverlay = false;
            l.isUpsideDown = false;
        }
        p.icon = st;
        p.iconH = st.boundingBoxHeight;
        p.iconScale = ICON_PX * PX / Math.max(0.3f, Math.max(st.boundingBoxWidth, st.boundingBoxHeight));

        p.count = g.size();
        p.text = Component.literal("×" + p.count).getVisualOrderText();
        p.textW = mc.font.width(p.text);
        p.bg = (int) (mc.options.getBackgroundOpacity(0.25f) * 255) << 24;
        return p;
    }

    static int readCramLimit(Minecraft mc) {
        var server = mc.getSingleplayerServer();
        if (server == null) {                                // on servers the client can't read game rules: per-server setting
            String key = serverKey(mc);
            try { return key == null ? 24 : Integer.parseInt(CONFIG.getProperty(key, "24")); } catch (NumberFormatException e) { return 24; }
        }
        var lvl = server.getLevel(mc.level.dimension());
        return lvl == null ? cramLimit : lvl.getGameRules().get(GameRules.MAX_ENTITY_CRAMMING);
    }

    /** Cramming damage on a server: the hurt mob had >= limit others on it, so the limit is at most that. */
    public static void onDamage(LivingEntity e, DamageSource src) {
        Minecraft mc = Minecraft.getInstance();
        if (!src.is(DamageTypes.CRAMMING) || mc.level == null || e.level() != mc.level) return;
        String key = serverKey(mc);
        if (key == null) return;                              // singleplayer reads the game rule
        int others = mc.level.getPushableEntities(e, e.getBoundingBox()).size();
        if (others <= 0) return;
        String old = CONFIG.getProperty(key);
        if (old != null && Integer.parseInt(old) <= others) return;
        CONFIG.setProperty(key, Integer.toString(others));
        saveConfig();
        cramLimit = others;
        piles = List.of();                                    // recolour on the next scan
        if (mc.player != null)
            mc.player.sendSystemMessage(Component.literal("[MobStack] ").withStyle(ChatFormatting.GOLD)
                    .append(Component.literal("лимит толкучки на сервере: " + others).withStyle(ChatFormatting.WHITE)));
    }

    // ---------------------------------------------------------------- render

    /** white below the limit, orange exactly at it (one more and they start dying), red above it */
    static int color(int count) {
        int lim = cramLimit;
        if (lim <= 0 || count < lim) return 0xFFFFFFFF;
        return count == lim ? 0xFFFF9A1F : 0xFFFF4040;
    }

    static void render(LevelRenderContext ctx) {
        List<Pile> list = piles;
        if (list.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        var dispatcher = mc.getEntityRenderDispatcher();
        var cam = ctx.levelState().cameraRenderState;
        var collector = ctx.submitNodeCollector();
        float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        PoseStack ps = ctx.poseStack();

        for (Pile p : list) {
            double cx = 0, cz = 0, top = -1e9;
            int alive = 0;
            for (Mob m : p.mobs) {
                if (m.isRemoved()) continue;
                double x = m.xo + (m.getX() - m.xo) * partial, z = m.zo + (m.getZ() - m.zo) * partial;
                double y = m.yo + (m.getY() - m.yo) * partial + m.getBbHeight();
                cx += x; cz += z; if (y > top) top = y;
                alive++;
            }
            if (alive < MIN_COUNT) continue;
            cx /= alive; cz /= alive;

            float total = ICON_PX + GAP_PX + p.textW, left = -total / 2f;

            ps.pushPose();
            ps.translate(cx - cam.pos.x, top + 0.45 - cam.pos.y, cz - cam.pos.z);
            ps.rotate(cam.orientation);                       // billboard: X right, Y up, Z to the viewer

            ps.pushPose();
            ps.translate((left + ICON_PX / 2f) * PX, -p.iconH * p.iconScale / 2f, 0.02f);
            ps.scale(p.iconScale, p.iconScale, p.iconScale * FLAT);
            dispatcher.submit(p.icon, cam, 0, 0, 0, ps, collector);
            ps.popPose();

            ps.scale(PX, -PX, PX);
            int col = color(p.count);
            float tx = left + ICON_PX + GAP_PX;
            collector.submitTextBackground(ps, left - 2, -6, left + total + 2, 6, p.bg, Font.DisplayMode.SEE_THROUGH, LightCoordsUtil.FULL_BRIGHT);
            collector.submitText(ps, tx, -4, p.text, false, Font.DisplayMode.SEE_THROUGH, LightCoordsUtil.FULL_BRIGHT, (col & 0xFFFFFF) | 0x60000000, 0, 0);
            collector.submitText(ps, tx, -4, p.text, false, Font.DisplayMode.NORMAL, LightCoordsUtil.FULL_BRIGHT, col, 0, 0);
            ps.popPose();
        }
    }
}
