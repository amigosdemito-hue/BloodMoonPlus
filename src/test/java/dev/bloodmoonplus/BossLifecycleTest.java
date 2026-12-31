package dev.bloodmoonplus;

import dev.bloodmoonplus.config.WorldConfig;
import dev.bloodmoonplus.config.WorldConfigRegistry;
import net.kyori.adventure.bossbar.BossBar;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.damage.DamageSource;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityTransformEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BossLifecycleTest {
    private final BloodMoonPlus plugin = mock(BloodMoonPlus.class);
    private final BossManager bosses = new BossManager(plugin);
    private final EventListener listener = new EventListener(plugin);
    private final World world = mock(World.class);
    private final UUID id = UUID.randomUUID();
    private final LivingEntity boss = mock(LivingEntity.class);
    private BossManager.Instance instance;

    @BeforeEach void prepare() {
        when(world.getName()).thenReturn("world");
        when(plugin.bosses()).thenReturn(bosses);
        when(boss.getUniqueId()).thenReturn(id);
        var def = new BossManager.BossDef("rey_zombi", "Rey", EntityType.ZOMBIE, 300, 2, 1, 1, 0,
                BossBar.Color.RED, BossBar.Overlay.PROGRESS, Map.of(), List.of(), "boss_rey_zombi",
                "boss_top_damage", true, 500, 0, 0.6, 1.5, false);
        instance = new BossManager.Instance(id, def, 1, world, false);
        bosses.track(instance);
    }

    @Test void unloadKeepsDamageAndPhaseForSameUuid() {
        try (var server = mockStatic(Bukkit.class)) {
            var player = mock(Player.class);
            UUID playerId = UUID.randomUUID();
            when(player.getUniqueId()).thenReturn(playerId);
            instance.enraged = true;
            bosses.addDamage(boss, player, 15);
            var unload = mock(EntitiesUnloadEvent.class);
            when(unload.getEntities()).thenReturn(List.of(boss));
            listener.onEntitiesUnload(unload);
            bosses.tick();
            assertTrue(bosses.suspended(id));
            assertTrue(bosses.aliveSnapshots().isEmpty());
            server.verify(() -> Bukkit.getEntity(id), never());
            var reloaded = mock(LivingEntity.class);
            when(reloaded.getUniqueId()).thenReturn(id);
            var load = mock(EntitiesLoadEvent.class);
            when(load.getEntities()).thenReturn(List.of(reloaded));
            listener.onEntitiesLoad(load);
            assertFalse(bosses.suspended(id));
            assertTrue(bosses.isBoss(reloaded));
            bosses.addDamage(reloaded, player, 7);
            assertEquals(22.0, instance.damage.get(playerId));
            assertTrue(instance.enraged);
        }
    }

    @Test void bossTransformationIsBlockedButNormalMobCanChange() {
        var event = mock(EntityTransformEvent.class);
        when(event.getEntity()).thenReturn(boss);
        listener.protectBossForm(event);
        verify(event).setCancelled(true);
        var normal = mock(LivingEntity.class);
        when(event.getEntity()).thenReturn(normal);
        listener.protectBossForm(event);
        verify(event, times(1)).setCancelled(true);
    }

    @Test void delayedCleanupLeavesNewManualBossAlive() {
        try (var server = mockStatic(Bukkit.class)) {
            server.when(() -> Bukkit.getWorld("world")).thenReturn(world);
            when(world.getLivingEntities()).thenReturn(List.of(boss));
            var pdc = mock(PersistentDataContainer.class);
            when(boss.getPersistentDataContainer()).thenReturn(pdc);
            when(pdc.has(Keys.MOB, PersistentDataType.BYTE)).thenReturn(true);
            var events = new EventManager(plugin);
            var config = new YamlConfiguration();
            config.set("event.remove-mobs-on-end", true);
            config.set("cleanup.enabled", false);
            when(plugin.getConfig()).thenReturn(config);
            var empty = new YamlConfiguration();
            empty.createSection("items");
            empty.createSection("tables");
            plugin.rewards = new DimensionalLoot(empty, empty);
            events.reload();
            events.sweep("world");
            assertTrue(bosses.isBoss(boss));
            verify(boss, never()).remove();
        }
    }

    @Test void finalDamageSourceTakesPrecedenceOverPreviousHit() {
        var death = mock(EntityDeathEvent.class);
        var source = mock(DamageSource.class);
        var previous = mock(Player.class);
        var shooter = mock(Player.class);
        when(death.getDamageSource()).thenReturn(source);
        when(death.getEntity()).thenReturn(boss);
        when(boss.getKiller()).thenReturn(previous);
        assertNull(BossManager.finalAttacker(death));
        when(source.getCausingEntity()).thenReturn(shooter);
        assertSame(shooter, BossManager.finalAttacker(death));
    }

    @Test void environmentalDeathDoesNotPayOrConsumeRewardOnce() {
        var registry = mock(WorldConfigRegistry.class);
        when(plugin.worldConfigs()).thenReturn(registry);
        var config = new YamlConfiguration();
        config.set("Boss.Rewards.Enabled", true);
        config.set("Boss.Rewards.RequirePlayerKiller", true);
        config.set("Boss.Rewards.RewardOnce", true);
        config.set("Boss.Rewards.Commands", List.of("give %boss_killer% diamond;s"));
        when(registry.get("world")).thenReturn(new WorldConfig(config));
        var events = mock(EventManager.class);
        var session = new EventManager.Session(world, 10, 100, 1);
        when(plugin.events()).thenReturn(events);
        when(events.session(world)).thenReturn(session);
        bosses.giveBossRewards(boss, instance, null, mock(Player.class));
        assertFalse(session.bossRewardGiven);
        verifyNoInteractions(events);
    }
}
