package ru.sobytiya;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.block.Blocks;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.entity.boss.BossBar;
import net.minecraft.entity.boss.ServerBossBar;
import net.minecraft.entity.*;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.mob.*;
import net.minecraft.entity.passive.PigEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.network.packet.s2c.play.TitleS2CPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.GameRules;

import java.util.*;

import static net.minecraft.server.command.CommandManager.argument;
import static net.minecraft.server.command.CommandManager.literal;

public class SobytiyaMod implements ModInitializer {
    private static final int INTERVAL = 20 * 60 * 5; // 5 минут
    private static final Random RND = new Random();
    private static final String[] NAMES = {
        "Дроны", "СВО", "Полиция", "Буква Z", "Повестка", "Замедление интернета", "Инфляция",
        "Бензиновый кризис", "Отопление", "Ямы", "Труба", "Поликлиника", "Мошенники", "Субботник",
        "Санкции", "Импортозамещение", "Отключили свет", "Гопники", "Бабки у подъезда", "Медведь",
        "Коллекторы", "Бродячие собаки", "Пенсия", "Оливье", "Гололёд", "Сосульки", "Налоговая", "Пробка"};
    // длительность каждого события в тиках (0 = мгновенное)
    private static final int[] LENGTH = {
        1200, 3600, 1800, 2400, 1200, 900, 0, 0, 1200, 0, 400, 400, 300, 1800,
        0, 0, 1200, 1800, 1800, 1800, 1800, 1800, 0, 400, 800, 900, 0, 400};
    private final ServerBossBar bar = new ServerBossBar(Text.literal(""), BossBar.Color.RED, BossBar.Style.PROGRESS);

    interface Running {
        boolean tick(int t);                 // true = событие закончилось
        default void end() {}
        default void chat(ServerPlayerEntity p, String msg) {}
        default void leave(ServerPlayerEntity p) {}
    }

    private MinecraftServer server;
    private Running current, queued;
    private int time, timer, last;

    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTED.register(s -> {
            server = s;
            timer = 0;
            s.getGameRules().get(GameRules.KEEP_INVENTORY).set(true, s);
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(s -> {
            stop();
            queued = null;
            last = 0;
            bar.clearPlayers();
        });
        ServerPlayConnectionEvents.DISCONNECT.register((h, s) -> {
            if (current != null) current.leave(h.player);
            bar.removePlayer(h.player);
        });
        ServerMessageEvents.CHAT_MESSAGE.register((msg, sender, params) -> {
            if (current != null) current.chat(sender, msg.getContent().getString().trim());
        });
        ServerTickEvents.END_SERVER_TICK.register(s -> {
            if (players().isEmpty()) return;
            if (current != null && current.tick(time++)) {
                stop();
                if (queued != null) { current = queued; queued = null; time = 0; last = 2; }
            }
            if (++timer >= INTERVAL && current == null) {
                int n;
                do n = 1 + RND.nextInt(NAMES.length); while (n == last);
                start(n);
            }
            if (s.getTicks() % 10 == 0) updateBar();
        });
        // /sob - случайное событие, /sob 1..28 - выбранное (нужны читы)
        CommandRegistrationCallback.EVENT.register((d, reg, env) -> d.register(
            literal("sob").requires(src -> src.hasPermissionLevel(2))
                .executes(c -> {
                    stop();
                    start(1 + RND.nextInt(NAMES.length));
                    return 1;
                })
                .then(argument("n", IntegerArgumentType.integer(1, NAMES.length)).executes(c -> {
                    stop();
                    start(IntegerArgumentType.getInteger(c, "n"));
                    return 1;
                }))));
    }

    private void stop() {
        if (current != null) current.end();
        current = null;
    }

    private void start(int n) {
        timer = 0;
        time = 0;
        last = n;
        switch (n) {
            case 1 -> current = drones();
            case 2 -> current = arena();
            case 3 -> current = police();
            case 4 -> current = letterZ();
            case 5 -> current = summons();
            case 6 -> {
                say("Интернет замедлили! Всё грузится еле-еле.");
                effect(new StatusEffectInstance(StatusEffects.SLOWNESS, 900, 2));
                effect(new StatusEffectInstance(StatusEffects.MINING_FATIGUE, 900, 1));
            }
            case 7 -> inflation();
            case 8 -> {
                say("Бензиновый кризис! Бегать не на чем.");
                for (var p : players()) p.getHungerManager().setFoodLevel(6);
            }
            case 9 -> current = heating();
            case 10 -> potholes();
            case 11 -> current = pipe();
            case 12 -> {
                say("Очередь в поликлинике. Стой и жди 20 секунд.");
                effect(new StatusEffectInstance(StatusEffects.SLOWNESS, 400, 10));
            }
            case 13 -> current = scammers();
            case 14 -> current = subbotnik();
            case 15 -> {
                say("Санкции! То, что у тебя в руке, уходит с рынка (подбери).");
                for (var p : players()) p.dropSelectedItem(true);
            }
            case 16 -> {
                say("Импортозамещение! Предмет в руке стал вдвое менее прочным.");
                for (var p : players()) {
                    ItemStack s = p.getMainHandStack();
                    if (s.isDamageable()) s.setDamage(s.getDamage() + (s.getMaxDamage() - s.getDamage()) / 2);
                }
            }
            case 17 -> {
                say("Веерное отключение света!");
                effect(new StatusEffectInstance(StatusEffects.DARKNESS, 1200, 0));
            }
            case 18 -> current = mobs(EntityType.ZOMBIE, 3, "Гопник", "Есть чё? Идут гопники!");
            case 19 -> current = mobs(EntityType.WITCH, 2, "Баба Зина", "Бабки у подъезда тебя обсуждают!");
            case 20 -> current = mobs(EntityType.POLAR_BEAR, 1, "Медведь с балалайкой", "Медведь вышел погулять!");
            case 21 -> current = mobs(EntityType.PILLAGER, 2, "Коллектор", "Ты не платил кредит! Едут коллекторы.");
            case 22 -> current = mobs(EntityType.WOLF, 4, "Бродячий пёс", "Стая бродячих собак!");
            case 23 -> {
                say("Пришла пенсия: 2 хлеба и 1 изумруд. Не шикуй.");
                for (var p : players()) {
                    p.giveItemStack(new ItemStack(Items.BREAD, 2));
                    p.giveItemStack(new ItemStack(Items.EMERALD));
                }
            }
            case 24 -> {
                say("Доели прошлогодний оливье...");
                effect(new StatusEffectInstance(StatusEffects.NAUSEA, 400, 0));
                effect(new StatusEffectInstance(StatusEffects.HUNGER, 400, 0));
            }
            case 25 -> current = ice();
            case 26 -> current = icicles();
            case 27 -> tax();
            case 28 -> current = traffic();
        }
    }

    // ---------- 1. Дроны ----------
    private Running drones() {
        say("Воздушная тревога! Летят дроны!");
        List<CreeperEntity> list = new ArrayList<>();
        for (var p : players()) {
            for (int i = 0; i < 3; i++) {
                ServerWorld w = p.getServerWorld();
                CreeperEntity c = EntityType.CREEPER.create(w);
                c.refreshPositionAndAngles(p.getX() + RND.nextInt(31) - 15, p.getY() + 12,
                        p.getZ() + RND.nextInt(31) - 15, 0, 0);
                c.setCustomName(Text.literal("Дрон"));
                c.setNoGravity(true);
                c.setAiDisabled(true);
                w.spawnEntity(c);
                list.add(c);
            }
        }
        return new Running() {
            public boolean tick(int t) {
                for (var c : list) {
                    if (!c.isAlive()) continue;
                    var p = c.getWorld().getClosestPlayer(c, 64);
                    if (p == null) continue;
                    Vec3d d = p.getPos().add(0, 0.5, 0).subtract(c.getPos());
                    if (d.length() < 2.5) c.ignite();
                    if (d.length() > 1) {
                        Vec3d next = c.getPos().add(d.normalize().multiply(0.18));
                        c.setPosition(next.x, next.y, next.z);
                    }
                }
                return t > 1200 || list.stream().noneMatch(Entity::isAlive);
            }
            public void end() { list.forEach(Entity::discard); }
        };
    }

    // ---------- 2. СВО: арена в небе ----------
    record Home(ServerWorld world, Vec3d pos, float yaw, float pitch) {}

    private Running arena() {
        say("Все на СВО! Отбивайтесь от свиней-людоедов!");
        ServerWorld w = server.getOverworld();
        BlockPos c = new BlockPos(players().get(0).getBlockX(), 250, players().get(0).getBlockZ());
        List<BlockPos> placed = new ArrayList<>();
        for (int x = -10; x <= 10; x++)
            for (int z = -10; z <= 10; z++)
                for (int y = 0; y <= 3; y++) {
                    boolean wall = Math.abs(x) == 10 || Math.abs(z) == 10;
                    BlockPos b = c.add(x, y, z);
                    if ((y == 0 || wall) && w.getBlockState(b).isAir()) {
                        w.setBlockState(b, (y == 0 ? Blocks.STONE_BRICKS : Blocks.GLASS).getDefaultState());
                        placed.add(b);
                    }
                }
        Map<UUID, Home> homes = new HashMap<>();
        int i = 0;
        for (var p : players()) {
            homes.put(p.getUuid(), new Home(p.getServerWorld(), p.getPos(), p.getYaw(), p.getPitch()));
            p.stopRiding();
            p.teleport(w, c.getX() + 0.5 + i++ * 2, c.getY() + 1, c.getZ() - 6.5, 0, 0);
            p.giveItemStack(named(new ItemStack(Items.BOW), "Казённый лук"));
            p.giveItemStack(named(new ItemStack(Items.ARROW, 64), "Казённые стрелы"));
        }
        List<PigEntity> pigs = new ArrayList<>();
        for (int n = 0; n < 5; n++) {
            PigEntity pig = EntityType.PIG.create(w);
            pig.refreshPositionAndAngles(c.getX() - 4 + n * 2, c.getY() + 1, c.getZ() + 6, 180, 0);
            pig.setCustomName(Text.literal("Свин-людоед"));
            pig.setPersistent();
            w.spawnEntity(pig);
            pigs.add(pig);
        }
        return new Running() {
            public boolean tick(int t) {
                // погибший игрок выбывает и назад не телепортируется
                for (var p : players()) if (!p.isAlive()) homes.remove(p.getUuid());
                for (var pig : pigs) {
                    if (!pig.isAlive()) continue;
                    var p = w.getClosestPlayer(pig, 40);
                    if (p == null || !homes.containsKey(p.getUuid())) continue;
                    pig.getNavigation().startMovingTo(p, 1.1);
                    if (pig.squaredDistanceTo(p) < 2.5 && t % 20 == 0)
                        p.damage(w.getDamageSources().mobAttack(pig), 3);
                }
                return t > 3600 || homes.isEmpty() || pigs.stream().noneMatch(Entity::isAlive);
            }
            public void leave(ServerPlayerEntity p) { back(p, homes.remove(p.getUuid())); }
            public void end() {
                for (var p : players()) back(p, homes.remove(p.getUuid()));
                pigs.forEach(Entity::discard);
                placed.forEach(b -> w.setBlockState(b, Blocks.AIR.getDefaultState()));
            }
        };
    }

    private void back(ServerPlayerEntity p, Home h) {
        if (h == null) return;
        p.getInventory().remove(s -> s.getName().getString().startsWith("Казённ"),
                Integer.MAX_VALUE, p.playerScreenHandler.getCraftingInput());
        p.fallDistance = 0;
        p.teleport(h.world(), h.pos().x, h.pos().y, h.pos().z, h.yaw(), h.pitch());
    }

    // ---------- 3. Полиция ----------
    private Running police() {
        List<Entity> list = new ArrayList<>();
        var all = players();
        var victim = all.get(RND.nextInt(all.size()));
        say("На игрока " + name(victim) + " поступил ложный донос! Выехала полиция.");
        for (int i = 0; i < 2; i++) {
            VindicatorEntity v = EntityType.VINDICATOR.create(victim.getServerWorld());
            v.getAttributeInstance(EntityAttributes.GENERIC_MAX_HEALTH).setBaseValue(20);
            v.setHealth(20);
            v.equipStack(EquipmentSlot.MAINHAND, new ItemStack(Items.STICK));
            spawnNear(victim, v, "Полиция");
            v.setTarget(victim);
            list.add(v);
        }
        return timed(list, 1800);
    }

    // ---------- 4. Буква Z ----------
    private Running letterZ() {
        say("Пиши Z в чат каждые 30 секунд! Иначе старость.");
        Set<UUID> need = new HashSet<>();
        players().forEach(p -> need.add(p.getUuid()));
        return new Running() {
            public boolean tick(int t) {
                if (t == 0 || t % 600 != 0) return false;
                for (var p : players()) {
                    if (need.contains(p.getUuid()) && p.isAlive()) {
                        say(name(p) + " умер от старости");
                        p.damage(p.getServerWorld().getDamageSources().genericKill(), Float.MAX_VALUE);
                    }
                }
                if (t >= 2400) { say("Можно больше не писать."); return true; }
                players().forEach(p -> need.add(p.getUuid()));
                say("Следующие 30 секунд: пиши Z!");
                return false;
            }
            public void chat(ServerPlayerEntity p, String m) {
                if (m.equalsIgnoreCase("z")) need.remove(p.getUuid());
            }
        };
    }

    // ---------- 5. Повестка ----------
    private Running summons() {
        var all = players();
        var victim = all.get(RND.nextInt(all.size()));
        say(name(victim) + ", тебе повестка! Убегай от военкома 60 секунд.");
        HuskEntity h = EntityType.HUSK.create(victim.getServerWorld());
        spawnNear(victim, h, "Военком");
        h.addStatusEffect(new StatusEffectInstance(StatusEffects.SPEED, 1200, 0));
        return new Running() {
            public boolean tick(int t) {
                h.setTarget(victim);
                if (h.isAlive() && victim.isAlive() && h.getWorld() == victim.getWorld()
                        && h.squaredDistanceTo(victim) < 3) {
                    end();
                    queued = arena();
                    return true;
                }
                return t > 1200 || !h.isAlive() || !victim.isAlive() || victim.isDisconnected();
            }
            public void end() { h.discard(); }
        };
    }

    // ---------- 7. Инфляция ----------
    private void inflation() {
        say("Инфляция! Половина еды куда-то пропала.");
        for (var p : players()) {
            var inv = p.getInventory();
            for (int i = 0; i < inv.size(); i++) {
                ItemStack s = inv.getStack(i);
                if (s.contains(DataComponentTypes.FOOD)) s.decrement(s.getCount() / 2);
            }
        }
    }

    // ---------- 9. Отопление ----------
    private Running heating() {
        say("Отключили отопление! Грейся у костра 60 секунд.");
        return new Running() {
            public boolean tick(int t) {
                for (var p : players()) {
                    BlockPos b = p.getBlockPos();
                    boolean warm = BlockPos.stream(b.add(-4, -2, -4), b.add(4, 2, 4)).anyMatch(x -> {
                        var s = p.getWorld().getBlockState(x);
                        return s.isOf(Blocks.CAMPFIRE) || s.isOf(Blocks.FIRE) || s.isOf(Blocks.LAVA);
                    });
                    p.setFrozenTicks(warm ? 0 : 200);
                }
                return t > 1200;
            }
        };
    }

    // ---------- 10. Ямы ----------
    private void potholes() {
        say("Дороги не ремонтировали. Осторожно, яма!");
        for (var p : players()) {
            ServerWorld w = p.getServerWorld();
            for (int x = 0; x <= 1; x++)
                for (int z = 0; z <= 1; z++)
                    for (int y = 1; y <= 3; y++) {
                        BlockPos b = p.getBlockPos().add(x, -y, z);
                        // сундуки и бедрок не трогаем
                        if (w.getBlockEntity(b) == null && w.getBlockState(b).getHardness(w, b) >= 0)
                            w.breakBlock(b, true);
                    }
        }
    }

    // ---------- 11. Труба ----------
    private Running pipe() {
        say("Прорвало трубу! Потоп!");
        List<Map.Entry<ServerWorld, BlockPos>> water = new ArrayList<>();
        for (var p : players()) {
            BlockPos b = p.getBlockPos().up(2);
            if (p.getServerWorld().getBlockState(b).isAir()) {
                p.getServerWorld().setBlockState(b, Blocks.WATER.getDefaultState());
                water.add(Map.entry(p.getServerWorld(), b));
            }
        }
        return new Running() {
            public boolean tick(int t) { return t > 400; }
            public void end() {
                water.forEach(e -> e.getKey().setBlockState(e.getValue(), Blocks.AIR.getDefaultState()));
            }
        };
    }

    // ---------- 13. Мошенники ----------
    private Running scammers() {
        say("«Служба безопасности банка»: продиктуйте код! Напиши НЕТ за 15 секунд.");
        Set<UUID> safe = new HashSet<>();
        return new Running() {
            public boolean tick(int t) {
                if (t < 300) return false;
                for (var p : players()) {
                    if (safe.contains(p.getUuid())) continue;
                    var inv = p.getInventory();
                    for (var item : List.of(Items.DIAMOND, Items.EMERALD, Items.GOLD_INGOT, Items.IRON_INGOT))
                        inv.remove(s -> s.isOf(item), (inv.count(item) + 1) / 2,
                                p.playerScreenHandler.getCraftingInput());
                    say(name(p) + " отдал мошенникам половину сбережений");
                }
                return true;
            }
            public void chat(ServerPlayerEntity p, String m) {
                if (m.equalsIgnoreCase("нет")) safe.add(p.getUuid());
            }
        };
    }

    // ---------- 14. Субботник ----------
    private Running subbotnik() {
        say("Добровольно-принудительный субботник! Сдай 10 земли за 90 секунд.");
        Set<UUID> done = new HashSet<>();
        return new Running() {
            public boolean tick(int t) {
                for (var p : players()) {
                    if (!done.contains(p.getUuid()) && p.getInventory().count(Items.DIRT) >= 10) {
                        p.getInventory().remove(s -> s.isOf(Items.DIRT), 10,
                                p.playerScreenHandler.getCraftingInput());
                        done.add(p.getUuid());
                        say(name(p) + " отработал субботник");
                    }
                }
                if (t < 1800) return players().stream().allMatch(p -> done.contains(p.getUuid()));
                for (var p : players())
                    if (!done.contains(p.getUuid()))
                        p.addStatusEffect(new StatusEffectInstance(StatusEffects.WEAKNESS, 1200, 1));
                return true;
            }
        };
    }

    // ---------- таймер сверху ----------
    private void updateBar() {
        players().forEach(bar::addPlayer);
        int left = Math.max(0, INTERVAL - timer);
        String text = "Следующее событие через " + clock(left);
        if (current != null && last > 0)
            text = "Сейчас: " + NAMES[last - 1] + " (" + clock(Math.max(0, LENGTH[last - 1] - time))
                    + ") | следующее через " + clock(left);
        else if (last > 0)
            text += " | было: " + NAMES[last - 1];
        bar.setName(Text.literal(text));
        bar.setPercent(Math.min(1f, left / (float) INTERVAL));
    }

    private static String clock(int ticks) {
        int sec = ticks / 20;
        return String.format("%d:%02d", sec / 60, sec % 60);
    }

    // ---------- новые события ----------
    private Running mobs(EntityType<? extends MobEntity> type, int count, String title, String msg) {
        say(msg);
        List<Entity> list = new ArrayList<>();
        var all = players();
        for (int i = 0; i < count; i++) {
            var p = all.get(i % all.size());
            MobEntity m = type.create(p.getServerWorld());
            if (type == EntityType.PILLAGER)
                m.equipStack(EquipmentSlot.MAINHAND, new ItemStack(Items.CROSSBOW));
            spawnNear(p, m, title);
            if (m instanceof Angerable a) {
                a.setAngryAt(p.getUuid());
                a.setAngerTime(1800);
            }
            m.setTarget(p);
            list.add(m);
        }
        return timed(list, 1800);
    }

    private Running ice() {
        say("Гололёд! Дворник не пришёл.");
        return new Running() {
            public boolean tick(int t) {
                if (t % 40 == 0)
                    for (var p : players()) {
                        p.addVelocity(RND.nextDouble() - 0.5, 0.25, RND.nextDouble() - 0.5);
                        p.velocityModified = true;
                    }
                return t > 800;
            }
        };
    }

    private Running icicles() {
        say("С крыш падают сосульки! Спрячься под крышу.");
        return new Running() {
            public boolean tick(int t) {
                if (t > 100 && t % 80 == 0)
                    for (var p : players())
                        if (p.getServerWorld().isSkyVisible(p.getBlockPos().up()))
                            p.damage(p.getServerWorld().getDamageSources().fallingStalactite(null), 2);
                return t > 900;
            }
        };
    }

    private void tax() {
        say("Налоговая! Забирают 13% твоих ресурсов.");
        for (var p : players()) {
            var inv = p.getInventory();
            for (var item : List.of(Items.DIAMOND, Items.EMERALD, Items.GOLD_INGOT, Items.IRON_INGOT, Items.COAL))
                inv.remove(s -> s.isOf(item), (int) Math.ceil(inv.count(item) * 0.13),
                        p.playerScreenHandler.getCraftingInput());
        }
    }

    private Running traffic() {
        say("Пробка на 10 баллов!");
        List<Map.Entry<ServerWorld, BlockPos>> webs = new ArrayList<>();
        for (var p : players()) {
            ServerWorld w = p.getServerWorld();
            for (int x = -2; x <= 2; x++)
                for (int z = -2; z <= 2; z++) {
                    BlockPos b = p.getBlockPos().add(x, 0, z);
                    if (w.getBlockState(b).isAir()) {
                        w.setBlockState(b, Blocks.COBWEB.getDefaultState());
                        webs.add(Map.entry(w, b));
                    }
                }
        }
        return new Running() {
            public boolean tick(int t) { return t > 400; }
            public void end() {
                for (var e : webs)
                    if (e.getKey().getBlockState(e.getValue()).isOf(Blocks.COBWEB))
                        e.getKey().setBlockState(e.getValue(), Blocks.AIR.getDefaultState());
            }
        };
    }

    // ---------- помощники ----------
    private Running timed(List<Entity> list, int ticks) {
        return new Running() {
            public boolean tick(int t) { return t > ticks || list.stream().noneMatch(Entity::isAlive); }
            public void end() { list.forEach(Entity::discard); }
        };
    }

    private void spawnNear(ServerPlayerEntity p, MobEntity m, String title) {
        ServerWorld w = p.getServerWorld();
        BlockPos spot = p.getBlockPos();
        search:
        for (int i = 0; i < 20; i++) {
            BlockPos b = p.getBlockPos().add(RND.nextInt(17) - 8, 4, RND.nextInt(17) - 8);
            for (int y = 0; y < 10; y++, b = b.down()) {
                if (w.getBlockState(b).isAir() && w.getBlockState(b.up()).isAir()
                        && w.getBlockState(b.down()).isSolidBlock(w, b.down())) {
                    spot = b;
                    break search;
                }
            }
        }
        m.refreshPositionAndAngles(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5, 0, 0);
        m.setCustomName(Text.literal(title));
        m.setPersistent();
        w.spawnEntity(m);
    }

    private List<ServerPlayerEntity> players() {
        return server.getPlayerManager().getPlayerList();
    }

    private static String name(ServerPlayerEntity p) {
        return p.getGameProfile().getName();
    }

    private static ItemStack named(ItemStack s, String n) {
        s.set(DataComponentTypes.CUSTOM_NAME, Text.literal(n));
        return s;
    }

    private void effect(StatusEffectInstance e) {
        players().forEach(p -> p.addStatusEffect(new StatusEffectInstance(e)));
    }

    private void say(String s) {
        server.getPlayerManager().broadcast(Text.literal("§c[Событие] §f" + s), false);
        players().forEach(p -> p.networkHandler.sendPacket(new TitleS2CPacket(Text.literal("§cСобытие!"))));
    }
}
