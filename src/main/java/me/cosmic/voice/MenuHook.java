package me.cosmic.voice;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;

/** Mod Menu: the "Configure" button opens our settings screen */
public class MenuHook implements ModMenuApi {
    @Override public ConfigScreenFactory<?> getModConfigScreenFactory() { return VoiceScreen::new; }
}
