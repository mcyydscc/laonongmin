package cn.laonongmin.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.KeyMapping;

/**
 * Client entrypoint: four client-only key mappings, a client tick hook and a join hook.
 * Nothing is registered on the server and no custom packets are sent.
 */
public class LaoNongMinClient implements ClientModInitializer {
    // Minecraft 26.3 uses USB HID keyboard usage codes (F6=63, F7=64, F8=65, F9=66), not old GLFW codes.
    private static final int KEY_F6 = InputConstants.KEY_F6;
    private static final int KEY_F7 = InputConstants.KEY_F7;
    private static final int KEY_F8 = InputConstants.KEY_F8;
    private static final int KEY_F9 = InputConstants.KEY_F9;
    private static final int KEY_F10 = InputConstants.KEY_F10;

    private static KeyMapping pos1Key;
    private static KeyMapping pos2Key;
    private static KeyMapping cropKey;
    private static KeyMapping toggleKey;
    private static KeyMapping harvestKey;

    @Override
    public void onInitializeClient() {
        pos1Key = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.laonongmin.pos1", KEY_F6, KeyMapping.Category.GAMEPLAY));
        pos2Key = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.laonongmin.pos2", KEY_F7, KeyMapping.Category.GAMEPLAY));
        cropKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.laonongmin.crop", KEY_F8, KeyMapping.Category.GAMEPLAY));
        toggleKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.laonongmin.toggle", KEY_F9, KeyMapping.Category.GAMEPLAY));
        harvestKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.laonongmin.harvest", KEY_F10, KeyMapping.Category.GAMEPLAY));

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (pos1Key.consumeClick()) {
                ClientFarmer.setCorner(client, 1);
            }
            while (pos2Key.consumeClick()) {
                ClientFarmer.setCorner(client, 2);
            }
            while (cropKey.consumeClick()) {
                ClientFarmer.cycleCrop(client);
            }
            while (toggleKey.consumeClick()) {
                ClientFarmer.toggle(client);
            }
            while (harvestKey.consumeClick()) {
                ClientFarmer.toggleHarvest(client);
            }
            ClientFarmer.tick(client);
        });

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> ClientFarmer.resetOnJoin());
    }
}
