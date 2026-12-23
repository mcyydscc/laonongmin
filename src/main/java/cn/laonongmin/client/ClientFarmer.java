package cn.laonongmin.client;

import cn.laonongmin.CropType;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.NetherWartBlock;
import net.minecraft.world.level.block.PitcherCropBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Client-side only helper. It never moves the player, never changes rotation and never sends
 * custom packets: all actions are ordinary vanilla block-use and inventory-click packets, so it
 * works while connected to a vanilla / unmodded server.
 *
 * Flow per client tick while enabled:
 *  - look for the chosen crop's substrate (farmland, or soul sand for nether wart) inside the
 *    selected cuboid that has air above and is within reach;
 *  - make sure the chosen seed is held in the main hand (moving it from the backpack with normal
 *    inventory clicks when needed);
 *  - right-click the farmland (ordinary use-item-on packet) up to RATE times per tick.
 * Non-farmland blocks are never considered. Already planted cells are not air and are skipped.
 *
 * Independent auto-harvest (F10): breaks only fully mature crops inside the same selection and in
 * reach, using the currently held main-hand item. It never switches the hotbar slot. Immature crops
 * are ignored. Melon/pumpkin fruits are included; their stems are not.
 */
public final class ClientFarmer {
    /** Attempts per client tick. Four keeps up with normal walking speed. */
    private static final int RATE = 4;
    /** Default vanilla block interaction range in 26.3. */
    private static final double MAX_REACH = 4.5;
    /** After an attempt, wait this many client ticks before retrying the same cell. */
    private static final int FAIL_RETRY_TICKS = 8;
    /** Vertical scan padding around eye height. */
    private static final int Y_PAD = 5;

    private static BlockPos pos1;
    private static BlockPos pos2;
    private static ResourceKey<Level> dimension;
    private static int cropIndex = 0;
    private static boolean active = false;
    private static boolean harvestActive = false;
    private static boolean waitingForSeeds = false;
    private static int lastCandidateCount = -1;
    private static int lastHarvestCount = -1;
    /** Vanilla destroy-progress target that is currently being broken (matters for melon/pumpkin). */
    private static BlockPos harvestBreaking = null;
    private static int tickCounter = 0;
    /** crop position -> game time before which we must not try it again */
    private static final Map<Long, Integer> COOLDOWN = new HashMap<>();

    private ClientFarmer() {
    }

    public static CropType crop() {
        CropType[] values = CropType.values();
        return values[Math.floorMod(cropIndex, values.length)];
    }

    /** Called when joining a world/server so selections never leak between servers. */
    public static void resetOnJoin() {
        pos1 = null;
        pos2 = null;
        dimension = null;
        cropIndex = 0;
        active = false;
        harvestActive = false;
        waitingForSeeds = false;
        lastCandidateCount = -1;
        lastHarvestCount = -1;
        harvestBreaking = null;
        COOLDOWN.clear();
        tickCounter = 0;
    }

    private static boolean hasRegion() {
        return pos1 != null && pos2 != null;
    }

    private static boolean regionInCurrentDimension(LocalPlayer player) {
        return hasRegion() && dimension != null && dimension.equals(player.level().dimension());
    }

    // ------------------------------------------------------------------ key actions

    public static void setCorner(Minecraft mc, int corner) {
        LocalPlayer player = mc.player;
        if (player == null) {
            return;
        }
        ResourceKey<Level> currentDim = player.level().dimension();
        if (dimension == null || !dimension.equals(currentDim)) {
            // First corner in this dimension: start a fresh selection.
            pos1 = null;
            pos2 = null;
            dimension = currentDim;
            active = false;
            harvestActive = false;
            harvestBreaking = null;
        }
        BlockPos pos = player.blockPosition().immutable();
        if (corner == 1) {
            pos1 = pos;
        } else {
            pos2 = pos;
        }
        lastCandidateCount = -1;
        lastHarvestCount = -1;
        showOverlay(mc, "角点 " + corner + " 已设在 " + coords(pos) + "（你脚所在的格）");
    }

    public static void cycleCrop(Minecraft mc) {
        LocalPlayer player = mc.player;
        if (player == null) {
            return;
        }
        CropType[] values = CropType.values();
        cropIndex = Math.floorMod(cropIndex + 1, values.length);
        waitingForSeeds = false;
        CropType crop = crop();
        int seeds = countSeeds(player.getInventory(), crop);
        showOverlay(mc, "作物切换为 " + crop.displayName() + "（种子：" + crop.seedName() + "，背包里有 " + seeds + " 个）");
    }

    public static void toggle(Minecraft mc) {
        LocalPlayer player = mc.player;
        if (player == null) {
            return;
        }
        if (active) {
            active = false;
            lastCandidateCount = -1;
            showOverlay(mc, "自动补种已关闭");
            return;
        }
        if (!hasRegion()) {
            showOverlay(mc, "先框选区域：站在农田一角和另一角，分别按 F6、F7");
            return;
        }
        if (!regionInCurrentDimension(player)) {
            showOverlay(mc, "选区在另一个维度，请重新按 F6、F7 框选");
            return;
        }
        active = true;
        waitingForSeeds = false;
        CropType crop = crop();
        showOverlay(mc, "自动补种已开启：" + crop.displayName() + "，只种选区内的空耕地；你正常走动即可");
    }

    public static void toggleHarvest(Minecraft mc) {
        LocalPlayer player = mc.player;
        if (player == null) {
            return;
        }
        if (harvestActive) {
            harvestActive = false;
            lastHarvestCount = -1;
            if (harvestBreaking != null && mc.gameMode != null) {
                mc.gameMode.stopDestroyBlock();
            }
            harvestBreaking = null;
            showOverlay(mc, "自动收获已关闭");
            return;
        }
        if (!hasRegion()) {
            showOverlay(mc, "先框选区域：站在农田一角和另一角，分别按 F6、F7");
            return;
        }
        if (!regionInCurrentDimension(player)) {
            showOverlay(mc, "选区在另一个维度，请重新按 F6、F7 框选");
            return;
        }
        harvestActive = true;
        harvestBreaking = null;
        showOverlay(mc, "自动收获已开启：只收选区内的成熟作物，使用当前手里的东西；没成熟的不收");
    }

    // ------------------------------------------------------------------ tick loop

    public static void tick(Minecraft mc) {
        tickCounter++;
        LocalPlayer player = mc.player;
        if (player == null || mc.level == null || mc.gameMode == null) {
            return;
        }
        if (!active && !harvestActive) {
            return;
        }
        // Pause while any GUI (inventory/chest/chat/pause) is open. Chat input also never causes
        // surprise inventory clicks.
        if (mc.gui.screen() != null) {
            return;
        }
        if (!player.isAlive() || player.isSpectator()) {
            return;
        }
        if (!regionInCurrentDimension(player)) {
            periodicOverlay(mc, player);
            return;
        }

        int gameTime = (int) mc.level.getGameTime();
        // Drop expired cooldown entries.
        COOLDOWN.entrySet().removeIf(e -> e.getValue() <= gameTime);

        // Harvest first, so if auto-plant is also enabled it can replant harvested cells.
        if (harvestActive) {
            harvestNearby(mc, player, gameTime);
        } else {
            lastHarvestCount = -1;
            harvestBreaking = null;
        }
        if (active) {
            plantNearby(mc, player, gameTime);
        } else {
            lastCandidateCount = -1;
        }

        periodicOverlay(mc, player);
    }

    private static void plantNearby(Minecraft mc, LocalPlayer player, int gameTime) {
        List<Candidate> candidates = findCandidates(mc, player);
        lastCandidateCount = candidates.size();
        int attempted = 0;
        CropType crop = crop();

        for (Candidate candidate : candidates) {
            if (attempted >= RATE) {
                break;
            }
            if (mc.gui.screen() != null) {
                break;
            }
            CropType nowCrop = crop();
            if (countSeeds(player.getInventory(), nowCrop) <= 0) {
                waitingForSeeds = true;
                break;
            }
            if (!isSeedHeld(player, nowCrop) && !ensureSeedInHand(mc, player, nowCrop)) {
                waitingForSeeds = !hasSeedsThatCanBeUsed(mc, player, nowCrop);
                break;
            }

            BlockPos cropPos = candidate.pos();
            // Re-check right before use: the block may have changed while earlier attempts in this tick ran.
            if (!isPlantable(mc, cropPos, nowCrop)) {
                continue;
            }

            InteractionResult result = plant(mc, player, cropPos);
            COOLDOWN.put(cropPos.asLong(), gameTime + FAIL_RETRY_TICKS);
            attempted++;
            waitingForSeeds = countSeeds(player.getInventory(), crop()) <= 0;
        }
    }

    /**
     * Breaks fully mature crops in the selection using the currently held item. The hotbar slot is
     * never changed here. Vanilla destroy-progress is used, so instantly-breakable crops finish in
     * one call and melon/pumpkin fruits are mined over several ticks.
     */
    private static void harvestNearby(Minecraft mc, LocalPlayer player, int gameTime) {
        for (int pass = 0; pass < RATE && mc.gui.screen() == null; pass++) {
            List<HarvestTarget> targets = findHarvestTargets(mc, player);
            lastHarvestCount = targets.size();
            if (targets.isEmpty()) {
                if (harvestBreaking != null && mc.gameMode != null) {
                    mc.gameMode.stopDestroyBlock();
                    harvestBreaking = null;
                }
                break;
            }

            boolean currentStillValid = false;
            if (harvestBreaking != null) {
                for (HarvestTarget target : targets) {
                    if (target.pos().equals(harvestBreaking)) {
                        currentStillValid = true;
                        break;
                    }
                }
            }
            if (!currentStillValid) {
                if (harvestBreaking != null && mc.gameMode != null) {
                    mc.gameMode.stopDestroyBlock();
                }
                harvestBreaking = targets.get(0).pos();
            }

            BlockPos pos = harvestBreaking;
            boolean started = mc.gameMode.continueDestroyBlock(pos, Direction.UP);
            if (started) {
                player.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, false);
            }

            if (isMatureCrop(mc.level.getBlockState(pos))) {
                // Still breaking (melon/pumpkin need mining progress, or the server rejected the break).
                break;
            }

            COOLDOWN.put(pos.asLong(), gameTime + FAIL_RETRY_TICKS);
            harvestBreaking = null;
        }
    }

    private static void periodicOverlay(Minecraft mc, LocalPlayer player) {
        if (tickCounter % 20 == 0) {
            showOverlay(mc, null);
        }
    }

    // ------------------------------------------------------------------ candidate search

    private record Candidate(BlockPos pos, double distSq) {
    }

    private static List<Candidate> findCandidates(Minecraft mc, LocalPlayer player) {
        List<Candidate> out = new ArrayList<>();
        lastCandidateCount = 0;
        if (!hasRegion() || mc.level == null) {
            return out;
        }
        int minX = Math.min(pos1.getX(), pos2.getX());
        int maxX = Math.max(pos1.getX(), pos2.getX());
        int minY = Math.min(pos1.getY(), pos2.getY());
        int maxY = Math.max(pos1.getY(), pos2.getY());
        int minZ = Math.min(pos1.getZ(), pos2.getZ());
        int maxZ = Math.max(pos1.getZ(), pos2.getZ());

        Vec3 eye = player.getEyePosition();
        // Stay a little inside the server's interaction range so latency/rounding never causes rejects.
        double reach = Math.min(MAX_REACH, player.blockInteractionRange()) - 0.10;
        if (reach <= 0.5) {
            return out;
        }
        double reachSq = reach * reach;
        int ex = (int) Math.floor(eye.x());
        int ey = (int) Math.floor(eye.y());
        int ez = (int) Math.floor(eye.z());

        int x0 = Math.max(minX, ex - 5);
        int x1 = Math.min(maxX, ex + 5);
        // Farmland is 15/16 blocks tall: standing on it puts the player's feet inside the farmland
        // block, so blockPosition() is one block BELOW the crop position. Conversely, standing on a
        // full block beside the field can put the selected corner one block ABOVE the crop position.
        // Allow +/-1 in Y around the selected layer(s) so both cases work; X/Z stay strict.
        int y0 = Math.max(minY - 1, ey - Y_PAD);
        int y1 = Math.min(maxY + 1, ey + Y_PAD);
        int z0 = Math.max(minZ, ez - 5);
        int z1 = Math.min(maxZ, ez + 5);

        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                for (int y = y0; y <= y1; y++) {
                    BlockPos cropPos = new BlockPos(x, y, z);
                    if (COOLDOWN.containsKey(cropPos.asLong())) {
                        continue;
                    }
                    double dx = x + 0.5 - eye.x();
                    double dy = y + 0.5 - eye.y();
                    double dz = z + 0.5 - eye.z();
                    double distSq = dx * dx + dy * dy + dz * dz;
                    if (distSq > reachSq) {
                        continue;
                    }
                    if (!isPlantable(mc, cropPos, crop())) {
                        continue;
                    }
                    out.add(new Candidate(cropPos.immutable(), distSq));
                }
            }
        }
        out.sort(Comparator.comparingDouble(Candidate::distSq));
        return out;
    }

    /**
     * Requirement: an air block directly above the correct substrate for the chosen crop.
     * Normal crops require farmland; nether wart requires soul sand; sugar cane requires dirt,
     * grass block, or sand with water horizontally adjacent to that substrate block (vanilla rule:
     * the water must be at the same Y as the substrate, not one block higher/lower). Everything
     * else in the selection is skipped.
     */
    private static boolean isPlantable(Minecraft mc, BlockPos cropPos, CropType crop) {
        if (mc.level == null) {
            return false;
        }
        BlockState above = mc.level.getBlockState(cropPos);
        if (!above.isAir()) {
            return false;
        }
        BlockPos substratePos = cropPos.below();
        BlockState below = mc.level.getBlockState(substratePos);
        if (crop.needsSoulSand()) {
            return below.is(Blocks.SOUL_SAND);
        }
        if (crop.needsWaterAdjacent()) {
            // Explicitly only dirt / grass block / sand. Farmland, coarse dirt, mud, soul sand, etc. are skipped.
            if (!below.is(Blocks.DIRT) && !below.is(Blocks.GRASS_BLOCK) && !below.is(Blocks.SAND)) {
                return false;
            }
            for (Direction direction : Direction.Plane.HORIZONTAL) {
                FluidState fluid = mc.level.getFluidState(substratePos.relative(direction));
                if (fluid.is(FluidTags.WATER)) {
                    return true;
                }
            }
            return false;
        }
        return below.is(Blocks.FARMLAND);
    }

    // ------------------------------------------------------------------ harvest target search

    private record HarvestTarget(BlockPos pos, double distSq) {
    }

    private static List<HarvestTarget> findHarvestTargets(Minecraft mc, LocalPlayer player) {
        List<HarvestTarget> out = new ArrayList<>();
        lastHarvestCount = 0;
        if (!hasRegion() || mc.level == null) {
            return out;
        }
        int minX = Math.min(pos1.getX(), pos2.getX());
        int maxX = Math.max(pos1.getX(), pos2.getX());
        int minY = Math.min(pos1.getY(), pos2.getY());
        int maxY = Math.max(pos1.getY(), pos2.getY());
        int minZ = Math.min(pos1.getZ(), pos2.getZ());
        int maxZ = Math.max(pos1.getZ(), pos2.getZ());

        Vec3 eye = player.getEyePosition();
        double reach = Math.min(MAX_REACH, player.blockInteractionRange()) - 0.10;
        if (reach <= 0.5) {
            return out;
        }
        double reachSq = reach * reach;
        int ex = (int) Math.floor(eye.x());
        int ey = (int) Math.floor(eye.y());
        int ez = (int) Math.floor(eye.z());

        int x0 = Math.max(minX, ex - 5);
        int x1 = Math.min(maxX, ex + 5);
        // +2 on the top end so the second block of a sugar cane column is still seen when the
        // selection was made one block lower (e.g. at the substrate layer).
        int y0 = Math.max(minY - 1, ey - Y_PAD);
        int y1 = Math.min(maxY + 2, ey + Y_PAD + 1);
        int z0 = Math.max(minZ, ez - 5);
        int z1 = Math.min(maxZ, ez + 5);

        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                for (int y = y0; y <= y1; y++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (COOLDOWN.containsKey(pos.asLong())) {
                        continue;
                    }
                    double dx = x + 0.5 - eye.x();
                    double dy = y + 0.5 - eye.y();
                    double dz = z + 0.5 - eye.z();
                    double distSq = dx * dx + dy * dy + dz * dz;
                    if (distSq > reachSq) {
                        continue;
                    }
                    BlockState harvestState = mc.level.getBlockState(pos);
                    boolean target = false;
                    if (harvestState.is(Blocks.SUGAR_CANE)) {
                        // Sugar cane: only the SECOND block from the bottom of a 2+ tall column is
                        // targeted. Breaking it keeps the bottom block and drops everything above.
                        // A single-block cane has no such block and is never touched.
                        if (mc.level.getBlockState(pos.below()).is(Blocks.SUGAR_CANE)
                                && !mc.level.getBlockState(pos.below(2)).is(Blocks.SUGAR_CANE)) {
                            int bottomY = y - 1;
                            if (bottomY >= minY - 1 && bottomY <= maxY + 1) {
                                target = true;
                            }
                        }
                    } else if (y >= minY - 1 && y <= maxY + 1 && isMatureCrop(harvestState)) {
                        target = true;
                    }
                    if (target) {
                        out.add(new HarvestTarget(pos.immutable(), distSq));
                    }
                }
            }
        }
        out.sort(Comparator.comparingDouble(HarvestTarget::distSq));
        return out;
    }

    /**
     * True only for fully mature, harvestable crop blocks. Immature crop stages return false.
     * Supported: wheat, carrots, potatoes, beetroots (CropBlock#isMaxAge), mature torchflower
     * (Blocks.TORCHFLOWER), lower half of a fully grown pitcher crop (age 4), nether wart (age 3),
     * and natural melon/pumpkin fruit blocks. Stems are intentionally not broken.
     * Sugar cane is handled separately in findHarvestTargets (harvest everything above the bottom
     * block, leaving the bottom block in place).
     */
    private static boolean isMatureCrop(BlockState state) {
        Block block = state.getBlock();
        if (block instanceof CropBlock crop) {
            // Covers wheat, carrots, potatoes, beetroots. TorchflowerCropBlock can never reach its
            // virtual max age here: it turns into Blocks.TORCHFLOWER instead.
            return crop.isMaxAge(state);
        }
        if (block == Blocks.TORCHFLOWER) {
            return true;
        }
        if (block == Blocks.PITCHER_CROP) {
            return state.getValue(PitcherCropBlock.HALF) == DoubleBlockHalf.LOWER
                    && state.getValue(PitcherCropBlock.AGE) >= PitcherCropBlock.MAX_AGE;
        }
        if (block == Blocks.NETHER_WART) {
            return state.getValue(NetherWartBlock.AGE) >= 3;
        }
        return block == Blocks.MELON || block == Blocks.PUMPKIN;
    }

    // ------------------------------------------------------------------ actual planting

    private static InteractionResult plant(Minecraft mc, LocalPlayer player, BlockPos cropPos) {
        BlockPos farmland = cropPos.below();
        Vec3 hitLocation = new Vec3(cropPos.getX() + 0.5, farmland.getY() + 1.0, cropPos.getZ() + 0.5);
        BlockHitResult hit = new BlockHitResult(hitLocation, Direction.UP, farmland, false);
        MultiPlayerGameMode gameMode = mc.gameMode;
        if (gameMode == null) {
            return InteractionResult.FAIL;
        }
        // Exact same client path as a vanilla right click on the farmland block.
        InteractionResult result = gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit);
        if (result.consumesAction()) {
            player.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, false);
        }
        return result;
    }

    // ------------------------------------------------------------------ seed / inventory handling

    private static boolean isSeedHeld(LocalPlayer player, CropType crop) {
        ItemStack stack = player.getMainHandItem();
        return !stack.isEmpty() && stack.getItem() == crop.seed();
    }

    private static boolean hasSeedsThatCanBeUsed(Minecraft mc, LocalPlayer player, CropType crop) {
        return countSeeds(player.getInventory(), crop) > 0;
    }

    /**
     * Makes sure a seed stack is in the main hand. If the hotbar already has the seed it only switches
     * the selected hotbar slot (the carried-item packet is sent by the next useItemOn call). If the
     * seed is only in the backpack, it moves it to an empty hotbar slot (or swaps it with the currently
     * selected slot) using ordinary inventory PICKUP clicks.
     */
    private static boolean ensureSeedInHand(Minecraft mc, LocalPlayer player, CropType crop) {
        Inventory inventory = player.getInventory();
        ItemStack held = player.getMainHandItem();
        if (!held.isEmpty() && held.getItem() == crop.seed()) {
            return true;
        }

        // 1) A seed is already somewhere in the hotbar: just select the biggest stack.
        int hotbarSlot = -1;
        int bestCount = 0;
        for (int i = 0; i < Inventory.getSelectionSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (!stack.isEmpty() && stack.getItem() == crop.seed() && stack.getCount() > bestCount) {
                hotbarSlot = i;
                bestCount = stack.getCount();
            }
        }
        if (hotbarSlot >= 0) {
            inventory.setSelectedSlot(hotbarSlot);
            return isSeedHeld(player, crop);
        }

        // 2) The seed is only in the backpack: move it into the hotbar with vanilla clicks.
        if (mc.gui.screen() != null || mc.gameMode == null) {
            return false;
        }
        if (player.containerMenu != player.inventoryMenu) {
            return false;
        }
        InventoryMenu menu = player.inventoryMenu;
        if (!menu.getCarried().isEmpty()) {
            return false;
        }

        int sourceInv = -1;
        bestCount = 0;
        for (int i = Inventory.getSelectionSize(); i < Inventory.INVENTORY_SIZE; i++) {
            ItemStack stack = inventory.getItem(i);
            if (!stack.isEmpty() && stack.getItem() == crop.seed() && stack.getCount() > bestCount) {
                sourceInv = i;
                bestCount = stack.getCount();
            }
        }
        if (sourceInv < 0) {
            return false;
        }

        int targetInv = -1;
        for (int i = 0; i < Inventory.getSelectionSize(); i++) {
            if (inventory.getItem(i).isEmpty()) {
                targetInv = i;
                break;
            }
        }
        boolean swap = false;
        if (targetInv < 0) {
            targetInv = inventory.getSelectedSlot();
            swap = true;
        }

        int sourceMenuSlot = findMenuSlot(menu, inventory, sourceInv);
        int targetMenuSlot = findMenuSlot(menu, inventory, targetInv);
        if (sourceMenuSlot < 0 || targetMenuSlot < 0) {
            return false;
        }

        MultiPlayerGameMode gameMode = mc.gameMode;
        int containerId = menu.containerId;
        click(gameMode, containerId, sourceMenuSlot, player); // pick up seeds
        click(gameMode, containerId, targetMenuSlot, player); // place them (or swap if target was full)
        if (swap) {
            click(gameMode, containerId, sourceMenuSlot, player); // park the old selected stack in the now-free backpack slot
        }
        if (!menu.getCarried().isEmpty()) {
            // Should not happen; try to put the cursor stack back and bail out.
            click(gameMode, containerId, sourceMenuSlot, player);
            return false;
        }
        if (inventory.getItem(targetInv).isEmpty() || inventory.getItem(targetInv).getItem() != crop.seed()) {
            return false;
        }
        inventory.setSelectedSlot(targetInv);
        return isSeedHeld(player, crop);
    }

    private static void click(MultiPlayerGameMode gameMode, int containerId, int menuSlot, LocalPlayer player) {
        gameMode.handleContainerInput(containerId, menuSlot, 0, ContainerInput.PICKUP, player);
    }

    private static int findMenuSlot(InventoryMenu menu, Inventory inventory, int inventoryIndex) {
        for (Slot slot : menu.slots) {
            if (slot.container == inventory && slot.getContainerSlot() == inventoryIndex) {
                return slot.index;
            }
        }
        return -1;
    }

    private static int countSeeds(Inventory inventory, CropType crop) {
        int count = 0;
        for (int i = 0; i < Inventory.INVENTORY_SIZE; i++) {
            ItemStack stack = inventory.getItem(i);
            if (!stack.isEmpty() && stack.getItem() == crop.seed()) {
                count += stack.getCount();
            }
        }
        return count;
    }

    // ------------------------------------------------------------------ overlay status

    private static String coords(BlockPos pos) {
        return pos.getX() + ", " + pos.getY() + ", " + pos.getZ();
    }

    private static String selectionText(LocalPlayer player) {
        if (pos1 == null && pos2 == null) {
            return "未框选";
        }
        if (pos1 == null) {
            return "只设了角点2";
        }
        if (pos2 == null) {
            return "只设了角点1";
        }
        if (dimension == null || !dimension.equals(player.level().dimension())) {
            return "选区在其他维度";
        }
        int dx = Math.abs(pos1.getX() - pos2.getX()) + 1;
        int dy = Math.abs(pos1.getY() - pos2.getY()) + 1;
        int dz = Math.abs(pos1.getZ() - pos2.getZ()) + 1;
        return "选区 " + dx + "×" + dy + "×" + dz;
    }

    private static String statusText(LocalPlayer player) {
        CropType crop = crop();
        int seeds = countSeeds(player.getInventory(), crop);
        String plantState;
        if (!active) {
            plantState = "种植关";
        } else if (seeds <= 0) {
            plantState = "缺" + crop.seedName() + "暂停";
        } else {
            plantState = "种植中";
        }
        String harvestState = harvestActive ? "收获中" : "收获关";

        StringBuilder near = new StringBuilder();
        if (lastCandidateCount >= 0) {
            near.append("可种 ").append(lastCandidateCount);
        }
        if (harvestActive && lastHarvestCount >= 0) {
            if (near.length() > 0) {
                near.append(' ');
            }
            near.append("可收 ").append(lastHarvestCount);
        }
        String nearPart = near.length() > 0 ? " | " + near : "";
        return "老农民 | " + selectionText(player) + nearPart + " | 作物 " + crop.displayName()
                + " | " + plantState + " | " + harvestState + " | 种子 " + seeds;
    }

    private static void showOverlay(Minecraft mc, String detail) {
        LocalPlayer player = mc.player;
        if (player == null) {
            return;
        }
        String text;
        if (detail == null) {
            text = statusText(player);
        } else {
            text = "老农民 | " + detail;
        }
        player.sendOverlayMessage(Component.literal(text).withStyle(ChatFormatting.GOLD));
    }
}
