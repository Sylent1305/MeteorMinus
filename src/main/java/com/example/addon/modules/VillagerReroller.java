package com.example.addon.modules;

import com.example.addon.AddonTemplate;
import meteordevelopment.meteorclient.events.entity.player.InteractBlockEvent;
import meteordevelopment.meteorclient.events.entity.player.InteractEntityEvent;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.meteorclient.utils.render.color.Color;
import meteordevelopment.meteorclient.utils.world.BlockUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.gui.screens.inventory.MerchantScreen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.network.protocol.game.ServerboundSelectTradePacket;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.Component;
import net.minecraft.ChatFormatting;
import net.minecraft.world.InteractionHand;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.phys.EntityHitResult;

import java.util.List;

public class VillagerReroller extends Module {
    private final SettingGroup sgGeneral = settings.getDefaultGroup();
    private final SettingGroup sgSafety = settings.createGroup("Safety & Alerts");

    private final Color GREEN = new Color(137, 243, 54);
    private final Color YELLOW = new Color(255, 222, 33);
    private final Color BLUE = new Color(143, 217, 251);
    private final Color ORANGE = new Color(255, 117, 24);

    private final Setting<List<String>> targetList = sgGeneral.add(new StringListSetting.Builder()
        .name("targets")
        .description("Format: name:min_level:max_price")
        .defaultValue(List.of("mending:1:20", "protection:4:32", "sharpness:5:24"))
        .build());

    private final Setting<Boolean> lockTrade = sgGeneral.add(new BoolSetting.Builder()
        .name("lock-trade")
        .description("Automatically buys the book to lock the trade if a perfect match is found.")
        .defaultValue(false)
        .build());

    private final Setting<Boolean> playSound = sgSafety.add(new BoolSetting.Builder()
        .name("play-sound")
        .defaultValue(true)
        .build());

    private final Setting<Boolean> useSafetyPause = sgSafety.add(new BoolSetting.Builder()
        .name("safety-pause")
        .defaultValue(true)
        .build());

    private final Setting<Double> priceTolerance = sgSafety.add(new DoubleSetting.Builder()
        .name("tolerance-%")
        .defaultValue(10.0)
        .min(0)
        .sliderMax(100)
        .visible(useSafetyPause::get)
        .build());

    private BlockPos stationPos;
    private Villager targetVillager;
    private State state = State.IDLE;
    private int ticksPassed = 0;
    private int interactAttempts = 0;
    private boolean pausedForPrice = false;

    public VillagerReroller() {
        super(AddonTemplate.METEOR_MINUS, "villager-reroller", "Advanced trade reroller.");
    }

    @Override
    public void onActivate() {
        ChatUtils.info("Reroller active. Select station, then villager.");
        state = State.SELECTING_STATION;
        pausedForPrice = false;
    }

    @EventHandler
    private void onTick(TickEvent.Post event) {
        if (pausedForPrice) {
            if (mc.options.keyAttack.isDown()) {
                pausedForPrice = false;
                mc.player.closeContainer();
                state = State.BREAKING;
                ChatUtils.info("Continuing reroll...");
            }
            return;
        }

        if (state == State.IDLE || targetVillager == null || stationPos == null) return;

        switch (state) {
            case BREAKING -> handleBreakingState();
            case PLACING -> handlePlacingState();
            case INTERACTING -> handleInteractingState();
            case CHECKING -> handleCheckingState();
        }
    }

    private void handleBreakingState() {
        if (mc.gui.screen() != null) {
            mc.player.closeContainer();
            return;
        }

        if (mc.level.getBlockState(stationPos).isAir()) {
            state = State.PLACING;
            ticksPassed = 0;
        } else {
            Rotations.rotate(Rotations.getYaw(stationPos), Rotations.getPitch(stationPos), () -> BlockUtils.breakBlock(stationPos, true));
        }
    }

    private void handlePlacingState() {
        ticksPassed++;
        if (ticksPassed < 10) return;

        int slot = findLecternSlot();
        if (slot == -1) {
            ChatUtils.error("No Lecterns!");
            toggle();
            return;
        }

        if (BlockUtils.place(stationPos, InteractionHand.MAIN_HAND, slot, true, 0, true, true, false)) {
            state = State.INTERACTING;
            ticksPassed = 0;
            interactAttempts = 0;
        }
    }

    private void handleInteractingState() {
        ticksPassed++;
        if (mc.gui.screen() instanceof MerchantScreen) {
            state = State.CHECKING;
            ticksPassed = 0;
            return;
        }

        if (ticksPassed > 20 && ticksPassed % 15 == 0) {
            Rotations.rotate(Rotations.getYaw(targetVillager), Rotations.getPitch(targetVillager), () -> {
                mc.gameMode.interact(mc.player, targetVillager, new EntityHitResult(targetVillager, targetVillager.getBoundingBox().getCenter()), InteractionHand.MAIN_HAND);
                interactAttempts++;
            });
        }

        if (interactAttempts > 10) state = State.BREAKING;
    }

    private void handleCheckingState() {
        ticksPassed++;
        if (mc.player.containerMenu instanceof MerchantMenu handler) {
            if (!handler.getOffers().isEmpty()) {
                processTrades(handler);
            } else if (ticksPassed > 60) {
                mc.player.closeContainer();
                state = State.INTERACTING;
            }
        }
    }

    private void processTrades(MerchantMenu handler) {
        for (int i = 0; i < handler.getOffers().size(); i++) {
            MerchantOffer offer = handler.getOffers().get(i);
            ItemStack book = offer.getResult();
            if (!(book.getItem() == Items.ENCHANTED_BOOK)) continue;

            ItemEnchantments enchants = book.get(DataComponents.STORED_ENCHANTMENTS);
            if (enchants == null) continue;

            for (var entry : enchants.entrySet()) {
                String foundName = entry.getKey().value().description().getString();
                int foundLevel = entry.getIntValue();
                int price = offer.getBaseCostA().getCount();

                for (String config : targetList.get()) {
                    if (evaluateTrade(config, foundName, foundLevel, price, i, handler)) return;
                }

                logSkippedTrade(foundName, foundLevel, price);
            }
        }

        mc.player.closeContainer();
        state = State.BREAKING;
    }

    private boolean evaluateTrade(String config, String name, int level, int price, int index, MerchantMenu handler) {
        try {
            String[] parts = config.split(":");
            String targetName = parts[0].trim().toLowerCase();
            int minLevel = Integer.parseInt(parts[1]);
            int maxPrice = Integer.parseInt(parts[2]);

            if (!isTargetMatch(name, targetName) || level < minLevel) return false;

            if (price <= maxPrice) {
                notifyPerfectMatch(name, level, price);
                if (lockTrade.get()) performLockBuy(index, handler);
                state = State.IDLE;
                toggle();
                return true;
            } else if (useSafetyPause.get()) {
                double limit = maxPrice * (1 + (priceTolerance.get() / 100.0));
                if (price <= limit) {
                    notifyNearMatch(name, level, price);
                    pausedForPrice = true;
                    return true;
                }
            }
        } catch (Exception ignored) {}
        return false;
    }

    private void performLockBuy(int tradeIndex, MerchantMenu handler) {
        MerchantOffer offer = handler.getOffers().get(tradeIndex);
        int emeraldsNeeded = offer.getBaseCostA().getCount();

        if (getInventoryCount(Items.EMERALD) >= emeraldsNeeded && getInventoryCount(Items.BOOK) >= 1) {
            mc.getConnection().send(new ServerboundSelectTradePacket(tradeIndex));
            // Mirror the selection locally so the client knows about the result it is about to pick up.
            handler.setSelectionHint(tradeIndex);
            handler.tryMoveItems(tradeIndex);

            // Shift-clicking the result would keep buying until the payment runs out, one book is enough to lock the trade.
            mc.gameMode.handleContainerInput(handler.containerId, 2, 0, ContainerInput.PICKUP, mc.player);
            putCursorStackInInventory(handler);
            ChatUtils.info("Trade locked!");
        } else {
            ChatUtils.error("Could not lock trade: Missing emeralds or books.");
        }
    }

    private void putCursorStackInInventory(MerchantMenu handler) {
        for (int i = 3; i < handler.slots.size() && !handler.getCarried().isEmpty(); i++) {
            if (!handler.getSlot(i).hasItem()) {
                mc.gameMode.handleContainerInput(handler.containerId, i, 0, ContainerInput.PICKUP, mc.player);
            }
        }
    }

    private int getInventoryCount(net.minecraft.world.item.Item item) {
        int count = 0;
        for (int i = 0; i < mc.player.getInventory().getContainerSize(); i++) {
            ItemStack stack = mc.player.getInventory().getItem(i);
            if (stack.getItem() == item) count += stack.getCount();
        }
        return count;
    }

    private boolean isTargetMatch(String foundName, String targetName) {
        String lowerFound = foundName.toLowerCase();
        if (lowerFound.equals(targetName)) return true;

        // "protection" is an enchantment of its own, so it shouldn't match "Fire Protection" and the like.
        if (isEnchantmentName(targetName)) return false;

        for (String word : lowerFound.split(" ")) {
            if (word.equals(targetName)) return true;
        }
        return false;
    }

    private boolean isEnchantmentName(String name) {
        return mc.level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).listElements()
            .anyMatch(enchantment -> enchantment.value().description().getString().equalsIgnoreCase(name));
    }

    private void notifyPerfectMatch(String name, int level, int price) {
        playMatchSound();
        mc.player.sendSystemMessage(Component.literal("PERFECT MATCH: ").setStyle(Style.EMPTY.withColor(GREEN.getPacked()))
            .append(Component.literal(name + " " + level).setStyle(Style.EMPTY.withColor(YELLOW.getPacked())))
            .append(Component.literal(" (").setStyle(Style.EMPTY.withColor(ChatFormatting.GRAY)))
            .append(Component.literal(price + " emeralds").setStyle(Style.EMPTY.withColor(GREEN.getPacked())))
            .append(Component.literal(")").setStyle(Style.EMPTY.withColor(ChatFormatting.GRAY))));
    }

    private void notifyNearMatch(String name, int level, int price) {
        playMatchSound();
        mc.player.sendSystemMessage(Component.literal("NEAR MATCH: ").setStyle(Style.EMPTY.withColor(ORANGE.getPacked()))
            .append(Component.literal(name + " " + level).setStyle(Style.EMPTY.withColor(YELLOW.getPacked())))
            .append(Component.literal(" at ").setStyle(Style.EMPTY.withColor(ChatFormatting.GRAY)))
            .append(Component.literal(price + " emeralds").setStyle(Style.EMPTY.withColor(ORANGE.getPacked()))));

        mc.player.sendSystemMessage(Component.literal("Press ").setStyle(Style.EMPTY.withColor(ChatFormatting.GRAY))
            .append(Component.literal("LEFT CLICK").setStyle(Style.EMPTY.withColor(BLUE.getPacked())))
            .append(Component.literal(" to continue or ").setStyle(Style.EMPTY.withColor(ChatFormatting.GRAY)))
            .append(Component.literal("DISABLE MODULE").setStyle(Style.EMPTY.withColor(ORANGE.getPacked())))
            .append(Component.literal(" to stop.").setStyle(Style.EMPTY.withColor(ChatFormatting.GRAY))));
    }

    private void logSkippedTrade(String name, int level, int price) {
        mc.player.sendSystemMessage(Component.literal("Skipping: ").setStyle(Style.EMPTY.withColor(ChatFormatting.GRAY))
            .append(Component.literal(name + " " + level + " ").setStyle(Style.EMPTY.withColor(YELLOW.getPacked())))
            .append(Component.literal("(").setStyle(Style.EMPTY.withColor(ChatFormatting.GRAY)))
            .append(Component.literal(price + " emeralds").setStyle(Style.EMPTY.withColor(GREEN.getPacked())))
            .append(Component.literal(")").setStyle(Style.EMPTY.withColor(ChatFormatting.GRAY))));
    }

    private void playMatchSound() {
        if (playSound.get() && mc.player != null) {
            mc.level.playSound(mc.player, mc.player.blockPosition(), SoundEvents.EXPERIENCE_ORB_PICKUP, mc.player.getSoundSource(), 1f, 1f);
        }
    }

    private int findLecternSlot() {
        for (int i = 0; i < 9; i++) {
            if (mc.player.getInventory().getItem(i).getItem() == Items.LECTERN) return i;
        }
        return -1;
    }

    @EventHandler
    private void onInteractBlockSelect(InteractBlockEvent event) {
        if (state == State.SELECTING_STATION) {
            stationPos = event.result.getBlockPos();
            state = State.SELECTING_VILLAGER;
            event.cancel();
        }
    }

    @EventHandler
    private void onInteractEntitySelect(InteractEntityEvent event) {
        if (state == State.SELECTING_VILLAGER && event.entity instanceof Villager villager) {
            targetVillager = villager;
            state = State.BREAKING;
            event.cancel();
        }
    }

    private enum State {
        IDLE, SELECTING_STATION, SELECTING_VILLAGER, BREAKING, PLACING, INTERACTING, CHECKING
    }
}
