package com.custom.zombieoverhaul;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AbstractGlassBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.Tags;
import net.minecraftforge.registries.ForgeRegistries;

import javax.annotation.Nullable;
import java.util.EnumSet;
import java.util.Locale;

/**
 * Сбалансированное ломание блоков зомби:
 * - Обычные, Бегуны и Прыгуны: деревянные двери/люки, стёкла/панели, деревянные заборы/калитки,
 *   листва, паутина, строительные леса и слабые блоки из установленных модов
 *   (Farmer's Delight, Dynamic Trees, Oh The Trees You'll Grow, Ad Astra, Everything Copper, Midgard, Naturalist и др.).
 * - Бронированные громилы: всё вышеперечисленное (в 2 раза быстрее) + доски и булыжник (ванильные и модовые).
 * - Защищены от разрушения: сундуки, рюкзаки, столы TaCZ, печки, кровати, железо, сталь, обсидиан и любые BlockEntity.
 * - Работает только при наличии активной цели и игрока в радиусе 40 блоков, чтобы деревни и города не разрушались в фоне.
 */
public class ZombieBreakBlockGoal extends Goal {
    private static final double PLAYER_ACTIVE_RADIUS = 40.0D;

    private final Zombie zombie;
    private final boolean juggernaut;

    @Nullable
    private BlockPos targetPos;
    private int breakTicks = 0;
    private int requiredTicks = 60;
    private int lastProgressStage = -1;
    private int scanCooldown = 0;

    public ZombieBreakBlockGoal(Zombie zombie, boolean juggernaut) {
        this.zombie = zombie;
        this.juggernaut = juggernaut;
        this.setFlags(EnumSet.of(Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        Level level = this.zombie.level();
        if (level.isClientSide()) return false;
        if (!level.getGameRules().getBoolean(GameRules.RULE_MOBGRIEFING)) return false;

        LivingEntity target = this.zombie.getTarget();
        if (target == null || !target.isAlive()) return false;

        // Если цель уже в пределах ближней атаки — бьём цель, а не блок
        double distToTargetSqr = this.zombie.distanceToSqr(target);
        if (distToTargetSqr < 2.25D && this.zombie.getSensing().hasLineOfSight(target)) {
            return false;
        }

        // Не разбираем постройки далеко от игрока
        if (level.getNearestPlayer(this.zombie, PLAYER_ACTIVE_RADIUS) == null) {
            return false;
        }

        if (this.scanCooldown > 0) {
            --this.scanCooldown;
            return false;
        }

        // Начинаем искать препятствие, если упёрлись или путь к цели заблокирован
        boolean blocked = this.zombie.horizontalCollision
                || this.zombie.getNavigation().isDone()
                || this.zombie.getNavigation().isStuck();
        if (!blocked) {
            return false;
        }

        BlockPos candidate = findBlockingBlock(level, target);
        if (candidate == null) {
            this.scanCooldown = 12;
            return false;
        }

        this.targetPos = candidate;
        this.breakTicks = 0;
        this.lastProgressStage = -1;
        this.requiredTicks = computeBreakTicks(level, candidate, level.getBlockState(candidate));
        return true;
    }

    @Override
    public boolean canContinueToUse() {
        if (this.targetPos == null) return false;
        Level level = this.zombie.level();
        LivingEntity target = this.zombie.getTarget();
        if (target == null || !target.isAlive()) return false;
        if (this.zombie.distanceToSqr(Vec3.atCenterOf(this.targetPos)) > 9.5D) return false;

        BlockState state = level.getBlockState(this.targetPos);
        if (state.isAir()) return false;
        return canZombieBreak(level, this.targetPos, state, this.juggernaut);
    }

    @Override
    public void tick() {
        if (this.targetPos == null) return;
        Level level = this.zombie.level();
        BlockState state = level.getBlockState(this.targetPos);
        if (state.isAir()) {
            stop();
            return;
        }

        Vec3 blockCenter = Vec3.atCenterOf(this.targetPos);
        this.zombie.getLookControl().setLookAt(blockCenter.x, blockCenter.y, blockCenter.z);

        ++this.breakTicks;

        if (this.breakTicks % 12 == 1) {
            this.zombie.swing(InteractionHand.MAIN_HAND);
            level.playSound(
                    null,
                    this.targetPos,
                    state.getSoundType().getHitSound(),
                    SoundSource.HOSTILE,
                    0.85F,
                    0.85F + this.zombie.getRandom().nextFloat() * 0.25F
            );
        }

        int stage = Math.min(9, (int) ((float) this.breakTicks / (float) Math.max(1, this.requiredTicks) * 10.0F));
        if (stage != this.lastProgressStage) {
            this.lastProgressStage = stage;
            level.destroyBlockProgress(this.zombie.getId(), this.targetPos, stage);
        }

        if (this.breakTicks >= this.requiredTicks) {
            level.destroyBlockProgress(this.zombie.getId(), this.targetPos, -1);
            level.destroyBlock(this.targetPos, true, this.zombie);
            this.targetPos = null;
            this.breakTicks = 0;
            this.lastProgressStage = -1;
            this.scanCooldown = 12;
        }
    }

    @Override
    public void stop() {
        if (this.targetPos != null) {
            this.zombie.level().destroyBlockProgress(this.zombie.getId(), this.targetPos, -1);
            this.targetPos = null;
        }
        this.breakTicks = 0;
        this.lastProgressStage = -1;
        this.scanCooldown = 10;
    }

    @Nullable
    private BlockPos findBlockingBlock(Level level, LivingEntity target) {
        double dx = target.getX() - this.zombie.getX();
        double dy = target.getY() - this.zombie.getY();
        double dz = target.getZ() - this.zombie.getZ();
        double horiz = Math.sqrt(dx * dx + dz * dz);

        int stepX = 0;
        int stepZ = 0;
        if (horiz > 0.05D) {
            double nx = dx / horiz;
            double nz = dz / horiz;
            stepX = Math.abs(nx) >= 0.35D ? (nx > 0 ? 1 : -1) : 0;
            stepZ = Math.abs(nz) >= 0.35D ? (nz > 0 ? 1 : -1) : 0;
        }

        BlockPos base = this.zombie.blockPosition();
        BlockPos[] candidates = new BlockPos[] {
                base.offset(stepX, 1, stepZ),
                base.offset(stepX, 0, stepZ),
                stepX != 0 ? base.offset(stepX, 1, 0) : base.offset(0, 1, stepZ),
                stepX != 0 ? base.offset(stepX, 0, 0) : base.offset(0, 0, stepZ),
                stepZ != 0 ? base.offset(0, 1, stepZ) : base.offset(stepX, 1, 0),
                stepZ != 0 ? base.offset(0, 0, stepZ) : base.offset(stepX, 0, 0),
                dy > 1.2D ? base.offset(stepX, 2, stepZ) : base.offset(stepX, -1, stepZ),
                dy > 1.2D ? base.above(2) : base.below()
        };

        for (BlockPos pos : candidates) {
            if (pos.equals(base) || pos.equals(base.above())) continue;
            if (this.zombie.distanceToSqr(Vec3.atCenterOf(pos)) > 6.5D) continue;
            BlockState state = level.getBlockState(pos);
            if (canZombieBreak(level, pos, state, this.juggernaut)) {
                return pos;
            }
        }
        return null;
    }

    private int computeBreakTicks(Level level, BlockPos pos, BlockState state) {
        if (isGlassLike(state) || state.is(BlockTags.LEAVES) || state.is(Blocks.COBWEB)) {
            return this.juggernaut ? 12 : 22; // ~0.6 - 1.1 сек
        }
        if (isCobblestoneLike(state)) {
            return 220; // ~11 сек (только громила)
        }
        if (isPlanksLike(state)) {
            return 130; // ~6.5 сек (только громила)
        }
        float speed = Math.max(0.2F, state.getDestroySpeed(level, pos));
        int baseTicks = Math.round(45.0F + speed * 25.0F);
        baseTicks = Math.max(30, Math.min(120, baseTicks));
        return this.juggernaut ? Math.max(20, baseTicks / 2) : baseTicks;
    }

    public static boolean canZombieBreak(Level level, BlockPos pos, BlockState state, boolean isJuggernaut) {
        if (state.isAir() || !state.getFluidState().isEmpty()) return false;
        if (state.hasBlockEntity()) return false; // Защита сундуков, рюкзаков, станков TaCZ, печек, машин Ad Astra и т.д.

        float destroySpeed = state.getDestroySpeed(level, pos);
        if (destroySpeed < 0.0F) return false; // Бедрок и неразрушимые блоки

        Block block = state.getBlock();
        ResourceLocation key = ForgeRegistries.BLOCKS.getKey(block);
        String namespace = key != null ? key.getNamespace().toLowerCase(Locale.ROOT) : "minecraft";
        String path = key != null ? key.getPath().toLowerCase(Locale.ROOT) : "";

        if (isProtectedBlock(state, path)) {
            return false;
        }

        // Уровень 1: слабые блоки (ломают все зомби — обычные, бегуны, прыгуны и громилы)
        if (isTier1WeakBlock(state, block, namespace, path, destroySpeed)) {
            return true;
        }

        // Уровень 2: доски и булыжник (только бронированные громилы)
        if (isJuggernaut && isJuggernautExtraBlock(state, namespace, path, destroySpeed)) {
            return true;
        }

        return false;
    }

    private static boolean isProtectedBlock(BlockState state, String path) {
        if (state.is(BlockTags.BEDS)
                || state.is(Tags.Blocks.CHESTS)
                || state.is(Tags.Blocks.BARRELS)
                || state.is(Tags.Blocks.ORES)
                || state.is(Tags.Blocks.STORAGE_BLOCKS)
                || state.is(Blocks.CRAFTING_TABLE)
                || state.is(Blocks.OBSIDIAN)
                || state.is(Blocks.CRYING_OBSIDIAN)
                || state.is(Blocks.RESPAWN_ANCHOR)
                || state.is(Blocks.REINFORCED_DEEPSLATE)) {
            return true;
        }
        return path.contains("chest")
                || path.contains("backpack")
                || path.contains("barrel")
                || path.contains("shulker")
                || path.contains("crafting_table")
                || path.contains("workbench")
                || path.contains("gun_smith")
                || path.contains("anvil")
                || path.contains("obsidian")
                || path.contains("reinforced")
                || path.contains("vault")
                || path.contains("bunker")
                || path.contains("airlock")
                || path.contains("sliding_door")
                || path.contains("spawner")
                || path.contains("portal");
    }

    private static boolean isMetalPath(String path) {
        return path.contains("iron")
                || path.contains("steel")
                || path.contains("desh")
                || path.contains("ostrum")
                || path.contains("calorite")
                || path.contains("etrium")
                || path.contains("netherite")
                || path.contains("metal")
                || path.contains("titanium");
    }

    private static boolean isGlassLike(BlockState state) {
        Block block = state.getBlock();
        if (state.is(Tags.Blocks.GLASS)
                || state.is(Tags.Blocks.GLASS_PANES)
                || block instanceof AbstractGlassBlock
                || block instanceof StainedGlassPaneBlock) {
            return true;
        }
        ResourceLocation key = ForgeRegistries.BLOCKS.getKey(block);
        if (key != null) {
            String path = key.getPath().toLowerCase(Locale.ROOT);
            return (path.contains("glass") || path.contains("window")) && !path.contains("tinted_reinforced");
        }
        return false;
    }

    private static boolean isTier1WeakBlock(BlockState state, Block block, String namespace, String path, float destroySpeed) {
        // 1. Двери и люки (деревянные и неметаллические, включая animated-doors, OTTYG, Ad Astra, Midgard)
        if (state.is(BlockTags.WOODEN_DOORS) || state.is(BlockTags.WOODEN_TRAPDOORS)) {
            return true;
        }
        if ((block instanceof DoorBlock || block instanceof TrapDoorBlock)
                && !isMetalPath(path)
                && !path.contains("copper")
                && destroySpeed <= 3.5F) {
            return true;
        }

        // 2. Стёкла и стеклянные панели (ванильные + Ad Astra, Big Lost City и др.)
        if (isGlassLike(state) && destroySpeed <= 2.5F) {
            return true;
        }

        // 3. Заборы и калитки (деревянные из ванили, OTTYG, Ad Astra, Midgard)
        if (state.is(BlockTags.WOODEN_FENCES)
                || state.is(BlockTags.FENCE_GATES)
                || state.is(Tags.Blocks.FENCES_WOODEN)
                || state.is(Tags.Blocks.FENCE_GATES_WOODEN)) {
            return true;
        }
        if ((block instanceof FenceBlock || block instanceof FenceGateBlock)
                && !isMetalPath(path)
                && !path.contains("brick")
                && !path.contains("stone")
                && destroySpeed <= 3.0F) {
            return true;
        }

        // 4. Слабые блоки (листва, шерсть, паутина, сено, бамбук, леса)
        if (state.is(BlockTags.LEAVES)
                || state.is(BlockTags.WOOL)
                || state.is(BlockTags.BAMBOO_BLOCKS)
                || state.is(Blocks.COBWEB)
                || state.is(Blocks.HAY_BLOCK)
                || state.is(Blocks.SCAFFOLDING)) {
            return true;
        }

        // 5. Слабые блоки из установленных модов со скриншота
        if ("farmersdelight".equals(namespace)) {
            // Соломенные тюки, татами, ковры/холст, защитные сетки, верёвки, ящики с овощами, компост
            return destroySpeed <= 2.0F && (path.contains("straw")
                    || path.contains("tatami")
                    || path.contains("canvas")
                    || path.contains("safety_net")
                    || path.contains("rope")
                    || path.contains("bale")
                    || path.contains("crate")
                    || path.contains("bag")
                    || path.contains("compost"));
        }

        if ("dynamictrees".equals(namespace)) {
            // Тонкие ветви и листва Dynamic Trees
            return destroySpeed <= 1.8F && (path.contains("leaves") || path.contains("branch") || path.contains("sapling"));
        }

        if ("everythingcopper".equals(namespace)) {
            // Решётки, цепи, слабые декоративные элементы (без медных дверей и цельных блоков)
            return destroySpeed <= 2.5F && (path.contains("grate") || path.contains("lantern") || path.contains("bar"));
        }

        if ("ad_astra".equals(namespace)) {
            // Вентиляции, решётки и стёкла Ad Astra (без герметичных стальных дверей и шлюзов)
            return destroySpeed <= 2.0F && (path.contains("glass") || path.contains("vent") || path.contains("grate") || path.contains("leaves"));
        }

        if ("oh_the_trees_youll_grow".equals(namespace)
                || "midgard".equals(namespace)
                || "naturalist".equals(namespace)
                || "big_lost_city".equals(namespace)
                || "takesapillage".equals(namespace)) {
            // Любые мягкие/слабые блоки из этих модов (листва, трава, солома, деревянные перегородки, стекло)
            return destroySpeed > 0.0F && destroySpeed <= 1.5F && !isMetalPath(path);
        }

        // Общий охват для остальных модов со скриншота: действительно хрупкие блоки (destroySpeed <= 1.0)
        if (!"minecraft".equals(namespace) && destroySpeed > 0.0F && destroySpeed <= 1.0F && !isMetalPath(path)) {
            return true;
        }

        return false;
    }

    private static boolean isPlanksLike(BlockState state) {
        if (state.is(BlockTags.PLANKS) || state.is(BlockTags.WOODEN_SLABS) || state.is(BlockTags.WOODEN_STAIRS)) {
            return true;
        }
        ResourceLocation key = ForgeRegistries.BLOCKS.getKey(state.getBlock());
        if (key != null) {
            String path = key.getPath().toLowerCase(Locale.ROOT);
            return path.contains("plank");
        }
        return false;
    }

    private static boolean isCobblestoneLike(BlockState state) {
        if (state.is(Tags.Blocks.COBBLESTONE)
                || state.is(Blocks.COBBLESTONE)
                || state.is(Blocks.MOSSY_COBBLESTONE)
                || state.is(Blocks.COBBLED_DEEPSLATE)
                || state.is(Blocks.COBBLESTONE_SLAB)
                || state.is(Blocks.COBBLESTONE_STAIRS)
                || state.is(Blocks.COBBLESTONE_WALL)
                || state.is(Blocks.MOSSY_COBBLESTONE_WALL)) {
            return true;
        }
        ResourceLocation key = ForgeRegistries.BLOCKS.getKey(state.getBlock());
        if (key != null) {
            String path = key.getPath().toLowerCase(Locale.ROOT);
            return path.contains("cobble");
        }
        return false;
    }

    private static boolean isJuggernautExtraBlock(BlockState state, String namespace, String path, float destroySpeed) {
        if (destroySpeed > 4.0F) return false;
        if (isMetalPath(path)) return false;

        if (isPlanksLike(state) || isCobblestoneLike(state)) {
            return true;
        }

        // Медные двери/люки из Everything Copper могут пробивать только громилы
        if ("everythingcopper".equals(namespace)
                && (state.getBlock() instanceof DoorBlock || state.getBlock() instanceof TrapDoorBlock)) {
            return true;
        }

        return false;
    }
}
