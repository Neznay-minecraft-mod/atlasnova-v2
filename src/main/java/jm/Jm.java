package jm;

import com.mojang.blaze3d.platform.InputConstants;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import org.lwjgl.glfw.GLFW;

/** Atlas Nova (id jmlite) — клиентский мод-карта. */
public class Jm implements ClientModInitializer {
    public static KeyMapping openKey, miniKey;
    /** Мобы рядом: {x, z, 1=враждебный / 0=мирный}. Игроков тут нет специально. */
    public static final List<double[]> mobs = new ArrayList<>();
    static boolean greeted, under, nether, enterWas;
    static int tick, ringR = -1, scanIdx, nearIdx;
    static final List<int[]> ring = new ArrayList<>();
    static final List<int[]> near = new ArrayList<>();

    @Override
    public void onInitializeClient() {
        Cfg.load();
        KeyMapping.Category cat = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("jmlite", "main"));
        openKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.jmlite.open", InputConstants.Type.KEYSYM, InputConstants.KEY_J, cat));
        miniKey = KeyMappingHelper.registerKeyMapping(new KeyMapping("key.jmlite.mini", InputConstants.Type.KEYSYM, InputConstants.KEY_K, cat));
        ClientTickEvents.START_CLIENT_TICK.register(Jm::startTick);
        ClientTickEvents.END_CLIENT_TICK.register(Jm::tick);
        ClientLifecycleEvents.CLIENT_STOPPING.register(c -> {
            Data.saveAll(false);
            Cfg.save();
        });
        HudElementRegistry.attachElementBefore(VanillaHudElements.CHAT, Identifier.fromNamespaceAndPath("jmlite", "minimap"), (g, dt) -> UI.hud(g, dt));
    }

    static boolean k(long wh, int key) {
        return GLFW.glfwGetKey(wh, key) == GLFW.GLFW_PRESS;
    }

    /** Режим призрака: игрок стоит на месте, клавиши читаем сами, камера летит отдельно. */
    static void startTick(Minecraft mc) {
        if (!UI.ghostOn || mc.player == null || mc.level == null) return;
        mc.options.keyUp.setDown(false);
        mc.options.keyDown.setDown(false);
        mc.options.keyLeft.setDown(false);
        mc.options.keyRight.setDown(false);
        mc.options.keyJump.setDown(false);
        mc.options.keyShift.setDown(false);
        mc.options.keySprint.setDown(false);
        mc.options.keyAttack.setDown(false);
        mc.options.keyUse.setDown(false);
        if (mc.gui.screen() != null) {
            enterWas = true;
            return;
        }
        long wh = mc.getWindow().handle();
        UI.ghostStep(mc, k(wh, 87), k(wh, 65), k(wh, 83), k(wh, 68), k(wh, 32), k(wh, 67), k(wh, 340) || k(wh, 341));
        boolean en = k(wh, 257) || k(wh, 335);
        if (en && !enterWas) UI.ghostMarker(mc);
        enterWas = en;
    }

    static String worldKey(Minecraft mc) {
        if (mc.getSingleplayerServer() != null) return "sp_" + mc.getSingleplayerServer().getWorldData().getLevelName();
        if (mc.getCurrentServer() != null) return "mp_" + mc.getCurrentServer().ip;
        return "unknown";
    }

    static String dimName(Minecraft mc) {
        String d = String.valueOf(mc.level.dimension());
        int i = d.lastIndexOf('/');
        if (i >= 0) d = d.substring(i + 1);
        return d.replace("]", "").trim();
    }

    static void tick(Minecraft mc) {
        while (openKey.consumeClick()) {
            if (UI.ghostOn) UI.ghostEnd();
            else if (mc.player != null && mc.gui.screen() == null) mc.gui.setScreen(new UI.MapScreen());
        }
        while (miniKey.consumeClick()) {
            Cfg.mini = !Cfg.mini;
            Cfg.save();
        }
        if (mc.player == null || mc.level == null) {
            if (!Data.world.isEmpty()) {
                Data.saveAll(true);
                Data.leave();
            }
            greeted = false;
            mobs.clear();
            UI.ghostOn = false;
            return;
        }
        if (!greeted) {
            greeted = true;
            mc.player.sendSystemMessage(Component.literal("Atlas Nova загружен. J — открыть карту"));
        }
        tick++;
        if (tick % 200 == 0) Data.cleanupShots();
        String dn = dimName(mc);
        nether = dn.contains("nether");
        int hm = mc.level.getHeight(Heightmap.Types.MOTION_BLOCKING, (int) Math.floor(mc.player.getX()), (int) Math.floor(mc.player.getZ()));
        under = nether || (mc.player.getY() < hm - 6 && !mc.level.canSeeSky(mc.player.blockPosition()));
        Data.enter(worldKey(mc), dn, under ? "#c" + Math.floorDiv((int) Math.floor(mc.player.getY()), 16) : "");

        if (Cfg.scan && tick % 3 == 0) scanNext(mc);
        if (tick % 10 == 0) updateMobs(mc);
        if (tick % 5 == 0) particles(mc);
        if (tick % 60 == 0) Data.pollShots();
        if (tick % 2400 == 0) Data.saveAll(true);
    }

    static void fillRings() {
        int r = Cfg.RADII[Cfg.radius];
        if (r == ringR) return;
        ringR = r;
        ring.clear();
        near.clear();
        for (int dz = -r; dz <= r; dz++) for (int dx = -r; dx <= r; dx++) ring.add(new int[] {dx, dz});
        ring.sort(Comparator.comparingInt(a -> a[0] * a[0] + a[1] * a[1]));
        for (int dz = -2; dz <= 2; dz++) for (int dx = -2; dx <= 2; dx++) near.add(new int[] {dx, dz});
        scanIdx = 0;
        nearIdx = 0;
    }

    static boolean flip;

    static void scanNext(Minecraft mc) {
        fillRings();
        int pcx = (int) Math.floor(mc.player.getX()) >> 4, pcz = (int) Math.floor(mc.player.getZ()) >> 4;
        flip = !flip;
        List<int[]> src = flip ? near : ring;
        for (int tries = 0; tries < 10; tries++) {
            int idx = flip ? nearIdx++ : scanIdx++;
            int[] o = src.get(idx % src.size());
            int cx = pcx + o[0], cz = pcz + o[1];
            if (!mc.level.hasChunk(cx, cz)) continue;
            Data.scanChunk(mc.level, cx, cz, (int) Math.floor(mc.player.getY()), under, nether);
            return;
        }
    }

    static void updateMobs(Minecraft mc) {
        mobs.clear();
        if (!Cfg.mobs) return;
        double px = mc.player.getX(), py = mc.player.getY(), pz = mc.player.getZ();
        double r = 96;
        List<Mob> l = mc.level.getEntitiesOfClass(Mob.class, new AABB(px - r, py - 48, pz - r, px + r, py + 48, pz + r));
        for (Mob m : l) {
            boolean hostile = m.getType().getCategory() == MobCategory.MONSTER;
            mobs.add(new double[] {m.getX(), m.getZ(), hostile ? 1 : 0});
            if (mobs.size() >= 200) break;
        }
    }

    static void particles(Minecraft mc) {
        double px = mc.player.getX(), pz = mc.player.getZ();
        Data.Path3 p = Data.path;
        if (p == null || p.x.length < 2 || !p.dim.equals(Data.dim)) return;
        int best = 0;
        double bd = Double.MAX_VALUE;
        for (int i = 0; i < p.x.length; i++) {
            double dx = p.x[i] + 0.5 - px, dz = p.z[i] + 0.5 - pz;
            double d = dx * dx + dz * dz;
            if (d < bd) {
                bd = d;
                best = i;
            }
        }
        if (best >= p.x.length - 3 && bd < 9) {
            Data.path = null;
            mc.player.sendSystemMessage(Component.literal("Atlas Nova: вы пришли к цели"));
            return;
        }
        // стрелки показываем только впереди по маршруту; пройденные скрываются, при возврате появляются снова
        for (int i = best + 1; i < Math.min(p.x.length - 1, best + 36); i += 3) {
            double dx = Integer.signum(p.x[i + 1] - p.x[i]), dz = Integer.signum(p.z[i + 1] - p.z[i]);
            if (dx == 0 && dz == 0) continue;
            double len = Math.sqrt(dx * dx + dz * dz);
            dx /= len;
            dz /= len;
            double cx = p.x[i] + 0.5, cz = p.z[i] + 0.5, y = p.y[i] + 0.15;
            mc.level.addParticle(ParticleTypes.END_ROD, cx + dx * 0.35, y, cz + dz * 0.35, 0, 0, 0);
            mc.level.addParticle(ParticleTypes.END_ROD, cx - dx * 0.15 - dz * 0.28, y, cz - dz * 0.15 + dx * 0.28, 0, 0, 0);
            mc.level.addParticle(ParticleTypes.END_ROD, cx - dx * 0.15 + dz * 0.28, y, cz - dz * 0.15 - dx * 0.28, 0, 0, 0);
        }
    }
}
