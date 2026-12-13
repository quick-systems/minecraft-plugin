package dev.xkotelek.quickshop.util;

import dev.xkotelek.quickshop.update.PluginDescriptor;
import org.bukkit.configuration.file.YamlConfiguration;

public final class PluginYml implements PluginDescriptor {
    @Override
    public String file() {
        return "plugin.yml";
    }

    @Override
    public Fields read(String text) throws Exception {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(text);
        return new Fields(yaml.getString("name"), yaml.getString("version"), yaml.getString("main"));
    }
}
