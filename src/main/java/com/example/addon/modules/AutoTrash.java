package com.example.addon.modules;

import com.example.addon.AddonTemplate;
import meteordevelopment.meteorclient.events.world.TickEvent;
import meteordevelopment.meteorclient.settings.*;
import meteordevelopment.meteorclient.systems.modules.Module;
import meteordevelopment.meteorclient.utils.player.ChatUtils;
import meteordevelopment.orbit.EventHandler;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.inventory.ContainerInput;

import java.util.ArrayList;
import java.util.List;

public class AutoTrash extends Module
{
    private final SettingGroup sgGeneral = settings.getDefaultGroup();

    public enum Mode
    {
        Whitelist,
        Blacklist
    }

    private final Setting<Mode> mode = sgGeneral.add(new EnumSetting.Builder<Mode>()
        .name("mode")
        .description("Whitelist: Trash items in list. Blacklist: Trash everything EXCEPT items in list.")
        .defaultValue(Mode.Whitelist)
        .build()
    );

    private final Setting<List<Item>> items = sgGeneral.add(new ItemListSetting.Builder()
        .name("items")
        .description("The items to filter.")
        .defaultValue(Items.DIRT, Items.COBBLESTONE)
        .build()
    );

    private final Setting<Boolean> smartTrash = sgGeneral.add(new BoolSetting.Builder()
        .name("smart-trash")
        .description("Only opens /trash if trashable items are found.")
        .defaultValue(true)
        .build()
    );

    private final Setting<Boolean> massDump = sgGeneral.add(new BoolSetting.Builder()
        .name("mass-dump")
        .description("Dumps all items into the trash bin in a single tick.")
        .defaultValue(false)
        .build()
    );

    private final Setting<Integer> delay = sgGeneral.add(new IntSetting.Builder()
        .name("delay")
        .description("Ticks between opening the trash bin.")
        .defaultValue(100)
        .min(10)
        .sliderMax(500)
        .build()
    );

    private final Setting<Integer> delayDump = sgGeneral.add(new IntSetting.Builder()
        .name("dump-delay")
        .description("Ticks between moving items.")
        .defaultValue(2)
        .min(0)
        .visible(() -> !massDump.get())
        .build()
    );

    private int timer;
    private int dumpTimer;
    private boolean sentCommand;
    private AbstractContainerMenu previousMenu;
    private final List<Integer> attemptedSlots = new ArrayList<>();

    public AutoTrash()
    {
        super(AddonTemplate.METEOR_MINUS, "auto-trash", "Dumps items into /trash based on filter mode.");
    }

    @Override
    public void onActivate()
    {
        timer = delay.get();
        dumpTimer = 0;
        sentCommand = false;
    }

    @EventHandler
    private void onTick(TickEvent.Pre event)
    {
        if (mc.player == null || mc.level == null)
        {
            sentCommand = false;
            return;
        }

        if (timer > 0 && !sentCommand)
        {
            timer--;
            return;
        }

        if (!sentCommand)
        {
            if (smartTrash.get() && !hasTrashableItems())
            {
                timer = delay.get();
                return;
            }
            previousMenu = mc.player.containerMenu;
            attemptedSlots.clear();
            ChatUtils.sendPlayerMsg("/trash");
            sentCommand = true;
            return;
        }

        if (mc.gui.screen() instanceof AbstractContainerScreen<?> screen && isTrashMenu(screen.getMenu()))
        {
            if (massDump.get())
            {
                while (dumpOneItem(screen))
                {
                }
                mc.player.closeContainer();
                sentCommand = false;
                timer = delay.get();
            }
            else
            {
                if (dumpTimer > 0)
                {
                    dumpTimer--;
                    return;
                }
                if (dumpOneItem(screen))
                {
                    dumpTimer = delayDump.get();
                }
                else
                {
                    mc.player.closeContainer();
                    sentCommand = false;
                    timer = delay.get();
                }
            }
        }
        else if (sentCommand && timer <= -20)
        {
            sentCommand = false;
            timer = delay.get();
        }
        else if (sentCommand)
        {
            timer--;
        }
    }

    /** Ignores the player's own inventory and any container that was already open before /trash was sent. */
    private boolean isTrashMenu(AbstractContainerMenu menu)
    {
        return menu != mc.player.inventoryMenu && menu != previousMenu;
    }

    private boolean shouldTrash(Item item)
    {
        boolean contains = items.get().contains(item);
        return mode.get() == Mode.Whitelist ? contains : !contains;
    }

    private boolean hasTrashableItems()
    {
        // Only the main inventory, armor and offhand can't be moved into the trash bin.
        for (int i = 0; i < Inventory.INVENTORY_SIZE; i++)
        {
            ItemStack stack = mc.player.getInventory().getItem(i);
            if (!stack.isEmpty() && shouldTrash(stack.getItem()))
            {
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
            // Skip slots that were already clicked, they stay filled when the trash bin is full.
            if (!slot.hasItem() || slot.container != mc.player.getInventory() || attemptedSlots.contains(i))
            {
                continue;
            }
            if (shouldTrash(slot.getItem().getItem()))
            {
                attemptedSlots.add(i);
                mc.gameMode.handleContainerInput(screen.getMenu().containerId, i, 0, ContainerInput.QUICK_MOVE, mc.player);
                return true;
            }
        }
        return false;
    }
}
