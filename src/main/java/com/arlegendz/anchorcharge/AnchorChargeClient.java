package com.arlegendz.anchorcharge;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.registry.tag.BlockTags;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Formatting;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;

/**
 * AnchorCharge 1.2.0
 *
 * KEY 3 (default)  - two quick steps, hotbar visibly jumps from slot to slot:
 *     anchor + glowstone in hotbar : anchor slot -> place, glowstone slot -> charge once
 *     else rail + cart in hotbar   : rail slot   -> place, cart slot      -> put the cart on the rail
 *
 * KEY 1 (default)  - from ANY hotbar slot:
 *     after a rail + cart run and a bow in the hotbar : bow slot, hold right-click (draw)
 *     otherwise : totem slot (or a bare hand if there's no totem) + right-click
 *
 * Both keys can be rebound in Options > Controls.
 */
public class AnchorChargeClient implements ClientModInitializer {

    public static final String MOD_ID = "anchorcharge";

    private enum Mode { NONE, ANCHOR, CART }

    private KeyBinding runKey;
    private KeyBinding totemKey;
    private AnchorChargeConfig config;

    // ---- key 3 state ----
    private boolean secondPending = false;  // true = first step done, second step still to do
    private int wait = 0;
    private Mode runMode = Mode.NONE;
    private Mode lastMode = Mode.NONE;      // what the most recent key-3 run did
    private int secondSlot = -1;
    private BlockPos placedPos;             // where the anchor / rail went
    private BlockPos anchorPos;             // last anchor we placed (used by key 1)

    // ---- key 1 bow state ----
    private boolean holdingBow = false;
    private int bowTicks = 0;

    @Override
    public void onInitializeClient() {
        config = AnchorChargeConfig.load();

        KeyBinding.Category category = KeyBinding.Category.create(Identifier.of(MOD_ID, "general"));
        runKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.anchorcharge.run", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_3, category));
        totemKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.anchorcharge.totem", InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_1, category));

        ClientTickEvents.END_CLIENT_TICK.register(this::onTick);
    }

    private void onTick(MinecraftClient client) {
        while (runKey.wasPressed()) {
            if (!secondPending) startRun(client);
        }
        while (totemKey.wasPressed()) {
            onTotemKey(client);
        }
        tickRun(client);
        tickBow(client);
    }

    // =====================================================================
    //  KEY 3
    // =====================================================================

    /** Step 1 happens immediately on the key press (no wasted tick). */
    private void startRun(MinecraftClient client) {
        ClientPlayerEntity player = client.player;
        if (player == null || client.world == null || client.interactionManager == null
                || client.currentScreen != null) return;

        // Need a block under the crosshair to place against; otherwise stay silent.
        if (!(client.crosshairTarget instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) return;

        // Sneaking turns "use block" into "place the held item", which would wreck the charge step.
        if (player.isSneaking()) {
            error(player, "Release sneak first");
            return;
        }

        PlayerInventory inv = player.getInventory();

        Mode mode;
        int first;
        int second;
        int anchor = findItem(inv, Items.RESPAWN_ANCHOR);
        int glow = findItem(inv, Items.GLOWSTONE);
        if (anchor >= 0 && glow >= 0) {
            mode = Mode.ANCHOR;
            first = anchor;
            second = glow;
        } else {
            int rail = findByIdSuffix(inv, "rail");        // rail, powered_rail, detector_rail, activator_rail
            int cart = findByIdSuffix(inv, "minecart");    // minecart, chest/furnace/tnt/hopper/... minecart
            if (rail < 0 || cart < 0) return;
            mode = Mode.CART;
            first = rail;
            second = cart;
        }

        // Where will the block end up? Replaceable blocks (grass, snow layer...) get replaced in place.
        BlockPos target = hit.getBlockPos();
        BlockPos pos = client.world.getBlockState(target).isReplaceable() ? target : target.offset(hit.getSide());

        // STEP 1: select the slot (visible) and place.
        inv.setSelectedSlot(first);
        interact(client, hit);

        runMode = mode;
        lastMode = mode;
        placedPos = pos;
        secondSlot = second;
        if (mode == Mode.ANCHOR) anchorPos = pos;

        secondPending = true;
        wait = Math.max(0, config.stepDelayTicks - 1);
        if (config.stepDelayTicks <= 0) doSecond(client); // delay 0 = same tick
    }

    private void tickRun(MinecraftClient client) {
        if (!secondPending) return;
        ClientPlayerEntity player = client.player;
        if (player == null || client.world == null || client.interactionManager == null || !player.isAlive()) {
            secondPending = false;
            return;
        }
        if (wait > 0) {
            wait--;
            return;
        }
        doSecond(client);
    }

    /** STEP 2: select the second slot (visible) and charge the anchor / put the cart on the rail. */
    private void doSecond(MinecraftClient client) {
        secondPending = false;
        ClientPlayerEntity player = client.player;
        if (player == null || client.world == null || client.interactionManager == null) return;

        BlockState state = client.world.getBlockState(placedPos);
        boolean placed = runMode == Mode.ANCHOR
                ? state.isOf(Blocks.RESPAWN_ANCHOR)
                : state.isIn(BlockTags.RAILS);
        if (!placed) {
            error(player, runMode == Mode.ANCHOR ? "Anchor was not placed" : "Rail was not placed");
            return;
        }
        if (player.isSneaking()) {
            error(player, "Release sneak first");
            return;
        }

        PlayerInventory inv = player.getInventory();
        if (inv.getStack(secondSlot).isEmpty()) return;

        inv.setSelectedSlot(secondSlot);
        interact(client, new BlockHitResult(Vec3d.ofCenter(placedPos), Direction.UP, placedPos, false));
    }

    // =====================================================================
    //  KEY 1
    // =====================================================================

    private void onTotemKey(MinecraftClient client) {
        ClientPlayerEntity player = client.player;
        if (player == null || client.world == null || client.interactionManager == null
                || client.currentScreen != null) return;

        PlayerInventory inv = player.getInventory();

        // Cart setup: switch to the bow and hold right-click (draw).
        if (lastMode == Mode.CART || !config.bowNeedsCartRun) {
            int bow = findItem(inv, Items.BOW);
            if (bow >= 0) {
                inv.setSelectedSlot(bow);
                client.options.useKey.setPressed(true);
                holdingBow = true;
                bowTicks = 0;
                return;
            }
        }

        // Otherwise: totem if we have one, else a bare hand.
        stopBow(client);
        int slot = findItem(inv, Items.TOTEM_OF_UNDYING);
        if (slot < 0) slot = findEmptySlot(inv);
        if (slot < 0) return; // no totem and no free slot: nothing sensible to hold

        // With an item in hand, sneaking would skip the block use (no detonation).
        if (player.isSneaking() && !inv.getStack(slot).isEmpty()) {
            error(player, "Release sneak first");
            return;
        }

        inv.setSelectedSlot(slot);
        rightClick(client);
    }

    /** Right-click: the anchor if there is one in reach, else the block you look at, else the air. */
    private void rightClick(MinecraftClient client) {
        ClientPlayerEntity player = client.player;

        BlockHitResult aimed = (client.crosshairTarget instanceof BlockHitResult h
                && h.getType() == HitResult.Type.BLOCK) ? h : null;

        // 1) you're looking at an anchor
        if (aimed != null && client.world.getBlockState(aimed.getBlockPos()).isOf(Blocks.RESPAWN_ANCHOR)) {
            interact(client, aimed);
            return;
        }
        // 2) the anchor we placed with key 3 is still there and in reach
        if (anchorPos != null && client.world.getBlockState(anchorPos).isOf(Blocks.RESPAWN_ANCHOR)
                && player.canInteractWithBlockAt(anchorPos, 0.0)) {
            interact(client, new BlockHitResult(Vec3d.ofCenter(anchorPos), Direction.UP, anchorPos, false));
            return;
        }
        // 3) any block you're looking at
        if (aimed != null) {
            interact(client, aimed);
            return;
        }
        // 4) air (works with a totem or a bare hand)
        ActionResult result = client.interactionManager.interactItem(player, Hand.MAIN_HAND);
        if (result.isAccepted() && result.shouldSwingHand()) {
            player.swingHand(Hand.MAIN_HAND);
        }
    }

    /** Keeps right-click held while key 1 is down, lets go (shoots) when you release it. */
    private void tickBow(MinecraftClient client) {
        if (!holdingBow) return;
        bowTicks++;
        boolean release = client.player == null
                || client.currentScreen != null
                || !totemKey.isPressed()
                || (config.bowAutoReleaseTicks > 0 && bowTicks >= config.bowAutoReleaseTicks);
        if (release) stopBow(client);
    }

    private void stopBow(MinecraftClient client) {
        if (!holdingBow) return;
        client.options.useKey.setPressed(false);
        holdingBow = false;
    }

    // =====================================================================
    //  helpers
    // =====================================================================

    private static void interact(MinecraftClient client, BlockHitResult hit) {
        ActionResult result = client.interactionManager.interactBlock(client.player, Hand.MAIN_HAND, hit);
        if (result.isAccepted() && result.shouldSwingHand()) {
            client.player.swingHand(Hand.MAIN_HAND);
        }
    }

    private static void error(ClientPlayerEntity player, String message) {
        player.sendMessage(Text.literal(message).formatted(Formatting.RED), true);
    }

    /** First hotbar slot (0-8) holding the item, or -1. */
    private static int findItem(PlayerInventory inv, Item item) {
        for (int i = 0; i < 9; i++) {
            if (inv.getStack(i).isOf(item)) return i;
        }
        return -1;
    }

    /** First hotbar slot whose item id ends with the given text ("rail", "minecart"), or -1. */
    private static int findByIdSuffix(PlayerInventory inv, String suffix) {
        for (int i = 0; i < 9; i++) {
            ItemStack stack = inv.getStack(i);
            if (stack.isEmpty()) continue;
            if (Registries.ITEM.getId(stack.getItem()).getPath().endsWith(suffix)) return i;
        }
        return -1;
    }

    /** The current slot if it's already empty, otherwise the first empty hotbar slot, or -1. */
    private static int findEmptySlot(PlayerInventory inv) {
        int current = inv.getSelectedSlot();
        if (inv.getStack(current).isEmpty()) return current;
        for (int i = 0; i < 9; i++) {
            if (inv.getStack(i).isEmpty()) return i;
        }
        return -1;
    }
}
