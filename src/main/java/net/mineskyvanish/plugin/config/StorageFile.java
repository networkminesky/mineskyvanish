package net.mineskyvanish.plugin.config;

import net.mineskyvanish.plugin.MineSkyVanish;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

public class StorageFile implements PluginFile<FileConfiguration> {

    private final MineSkyVanish plugin;
    private String name;
    private File file;
    private FileConfiguration config;

    public StorageFile(String name, MineSkyVanish plugin) {
        this.name = name;
        this.plugin = plugin;
        setup();
    }

    @Override
    public String getName() {
        return name;
    }

    private void setup() {
        file = new File(plugin.getDataFolder().getPath() + File.separator
                + name + ".yml");
        config = YamlConfiguration.loadConfiguration(file);
        save();
    }

    @Override
    public void reload() {
        setup();
    }

    @Override
    public FileConfiguration getConfig() {
        return config;
    }

    @Override
    public synchronized void save() {
        try {
            config.save(file);
        } catch (IOException e) {
            plugin.logException(e);
        }
    }

    /**
     * Escrita segura: grava em arquivo temporario e troca de forma atomica quando o
     * filesystem suporta, evitando data.yml truncado em crash.
     */
    public synchronized void saveAtomic() {
        File temp = new File(file.getParentFile(), file.getName() + ".tmp");
        try {
            config.save(temp);
            try {
                Files.move(temp.toPath(), file.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException notAtomic) {
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            plugin.logException(e);
            // ultimo recurso: grava direto no destino
            save();
        }
    }
}
