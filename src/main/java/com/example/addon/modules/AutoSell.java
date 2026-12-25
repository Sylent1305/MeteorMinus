package com.example.addon.modules;

import com.example.addon.AddonTemplate;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.meteorclient.utils.player.Rotations;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

public class AutoSell extends Module
{
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    public enum Mode
    {
        Whitelist,
        Blacklist
    }

    private final Setting<Mode> mode = sgGeneral.add(new EnumSetting.Builder<Mode>()
        .name("mode")
        .description("Whitelist: Only sell items in list. Blacklist: Sell everything EXCEPT items in list.")
        .defaultValue(Mode.Blacklist)
        .build()
    );

    private final Setting<List<Item>> filterItems = sgGeneral.add(new ItemListSetting.Builder()
        .name("filter-items")
        .description("Items to filter for the sell process.")
        .defaultValue(Items.DIAMOND_PICKAXE, Items.GOLDEN_APPLE, Items.NETHERITE_SWORD)
        .build()
    );

    private final Setting<String> sellCommand = sgGeneral.add(new StringSetting.Builder()
        .name("sell-command")
        .description("The command to open the sell interface.")
        .defaultValue("/sellgui")
        .build()
    );

    private final Setting<Boolean> repeatedSelling = sgGeneral.add(new BoolSetting.Builder()
        .name("repeated-selling")
        .description("Automatically re-opens the last chest until it is empty.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> massSteal = sgGeneral.add(new BoolSetting.Builder()
        .name("mass-steal")
        .description("Steals everything from the chest in one tick.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Boolean> massDump = sgGeneral.add(new BoolSetting.Builder()
        .name("mass-dump")
        .description("Dumps everything into the sell GUI in one tick.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Integer> stealDelay = sgGeneral.add(new IntSetting.Builder()
        .name("steal-delay")
        .description("Ticks between stealing items.")
        .defaultValue(2)
        .min(0)
        .visible(() -> !massSteal.get())
        .build()
    );

    private final Setting<Integer> dumpDelay = sgGeneral.add(new IntSetting.Builder()
        .name("dump-delay")
        .description("Ticks between dumping items.")
        .defaultValue(2)
        .min(0)
        .visible(() -> !massDump.get())
        .build()
    );

    private final Setting<Boolean> antiHopper = sgGeneral.add(new BoolSetting.Builder()
        .name("anti-hopper")
        .description("Prevents getting stuck on slots where hoppers refill items.")
        .defaultValue(true)
        .build()
    );

    private enum State
    {
        Idle,
        Stealing,
        SendingSell,
        OpeningSell,
        Dumping,
        Reopening
    }

    // The server handles a close-container packet later than a command sent right after it, which would close the
    // freshly opened sell GUI. Waiting a few ticks between the two keeps them in order.
    private static final int SELL_COMMAND_DELAY = 5;
    private static final int SELL_OPEN_TIMEOUT = 100;

    private State state = State.Idle;
    private int openTicks;
    private int timer;
    private BlockPos lastChestPos;
    private boolean chestEmpty;
    private final List<Integer> attemptedSlots = new ArrayList<>();

    public AutoSell()
    {
        super(AddonTemplate.METEOR_MINUS, "auto-sell", "Steals from chests and sells items based on filter.");
    }

    @Override
    public void onActivate()
    {
        state = State.Idle;
        timer = 0;
        lastChestPos = null;
        chestEmpty = false;
        attemptedSlots.clear();
    }

    @EventHandler
    private void onTick(TickEvent.Pre event)
    {
        if (mc.player == null || mc.level == null)
        {
            state = State.Idle;
            return;
        }

        if (timer > 0)
        {
            timer--;
            return;
        }

        switch (state)
        {
            case Idle ->
            {
                if (mc.gui.screen() instanceof ContainerScreen)
                {
                    if (mc.hitResult instanceof BlockHitResult hr)
                    {
                        lastChestPos = hr.getBlockPos();
                    }
                    attemptedSlots.clear();
                    chestEmpty = false;
                    state = State.Stealing;
                }
            }
            case Stealing ->
            {
                if (!(mc.gui.screen() instanceof ContainerScreen screen))
                {
                    state = State.Idle;
                    return;
                }

                if (mc.player.getInventory().getFreeSlot() == -1)
                {
                    chestEmpty = false;
                    mc.player.closeContainer();
                    startSelling();
                    return;
                }

                if (massSteal.get())
                {
                    while (stealOneItem(screen) && mc.player.getInventory().getFreeSlot() != -1)
                    {
                    }

                    if (mc.player.getInventory().getFreeSlot() == -1)
                    {
                        chestEmpty = false;
                    }
                    else
                    {
                        chestEmpty = !canStealMore(screen);
                    }

                    mc.player.closeContainer();
                    startSelling();
                }
                else
                {
                    if (!stealOneItem(screen))
                    {
                        chestEmpty = true;
                        mc.player.closeContainer();
                        startSelling();
                    }
                    else
                    {
                        timer = stealDelay.get();
                    }
                }
            }
            case SendingSell ->
            {
                ChatUtils.sendPlayerMsg(sellCommand.get());
                state = State.OpeningSell;
                openTicks = 0;
                timer = 10;
            }
            case OpeningSell ->
            {
                if (mc.gui.screen() instanceof AbstractContainerScreen && !(mc.gui.screen() instanceof InventoryScreen))
                {
                    state = State.Dumping;
                }
                else if (++openTicks > SELL_OPEN_TIMEOUT)
                {
                    error("No sell GUI opened after \"%s\".", sellCommand.get());
                    state = State.Idle;
                }
            }
            case Dumping ->
            {
                if (!(mc.gui.screen() instanceof AbstractContainerScreen<?> screen) || mc.gui.screen() instanceof InventoryScreen)
                {
                    state = State.Idle;
                    return;
                }

                if (massDump.get())
                {
                    while (dumpOneItem(screen))
                    {
                    }
                    finishDumping();
                }
                else
                {
                    if (!dumpOneItem(screen))
                    {
                        finishDumping();
                    }
                    else
                    {
                        timer = dumpDelay.get();
                    }
                }
            }
            case Reopening ->
            {
                if (lastChestPos == null || !repeatedSelling.get() || chestEmpty)
                {
                    state = State.Idle;
                    return;
                }

                Rotations.rotate(Rotations.getYaw(lastChestPos), Rotations.getPitch(lastChestPos), () ->
                {
                    mc.gameMode.useItemOn(mc.player, InteractionHand.MAIN_HAND, new BlockHitResult(new Vec3(lastChestPos.getX(), lastChestPos.getY(), lastChestPos.getZ()), Direction.UP, lastChestPos, false));
                });

                state = State.Idle;
                timer = 10;
            }
        }
    }

    private void startSelling()
    {
        state = State.SendingSell;
        timer = SELL_COMMAND_DELAY;
        attemptedSlots.clear();
    }

    private void finishDumping()
    {
        mc.player.closeContainer();
        if (repeatedSelling.get() && lastChestPos != null && !chestEmpty)
        {
            state = State.Reopening;
            timer = 5;
        }
        else
        {
            state = State.Idle;
        }
    }

    private boolean canStealMore(ContainerScreen screen)
    {
        for (int i = 0; i < screen.getMenu().slots.size(); i++)
        {
            Slot slot = screen.getMenu().slots.get(i);
            if (slot.container != mc.player.getInventory() && slot.hasItem())
            {
                if (antiHopper.get() && attemptedSlots.contains(i))
                {
                    continue;
                }
                return true;
            }
        }
        return false;
    }

    private boolean stealOneItem(ContainerScreen screen)
    {
        for (int i = 0; i < screen.getMenu().slots.size(); i++)
        {
            Slot slot = screen.getMenu().slots.get(i);
            if (slot.container != mc.player.getInventory() && slot.hasItem())
            {
                if (antiHopper.get() && attemptedSlots.contains(i))
                {
                    continue;
                }
                mc.gameMode.handleContainerInput(screen.getMenu().containerId, i, 0, ContainerInput.QUICK_MOVE, mc.player);
                attemptedSlots.add(i);
                return true;
            }
        }
        return false;
    }

    private boolean dumpOneItem(AbstractContainerScreen<?> screen)
    {
        for (int i = 0; i < screen.getMenu().slots.size(); i++)
        {
            Slot slot = screen.getMenu().slots.get(i);
            // Skip slots that were already clicked, they stay filled when the sell GUI is full.
            if (slot.container == mc.player.getInventory() && slot.hasItem() && !attemptedSlots.contains(i))
            {
                Item item = slot.getItem().getItem();
                boolean contains = filterItems.get().contains(item);
                boolean shouldSell = (mode.get() == Mode.Whitelist) ? contains : !contains;

                if (shouldSell)
                {
                    attemptedSlots.add(i);
                    mc.gameMode.handleContainerInput(screen.getMenu().containerId, i, 0, ContainerInput.QUICK_MOVE, mc.player);
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public void onDeactivate()
    {
        state = State.Idle;
        lastChestPos = null;
        attemptedSlots.clear();
    }
}

