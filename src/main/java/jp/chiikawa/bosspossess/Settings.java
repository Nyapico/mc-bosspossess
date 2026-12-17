package jp.chiikawa.bosspossess;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

record Settings(double followMaxGap, double lookRange, Map<String, Boss> bosses) {
    // group: ホイールの分類（0.2.0）。空なら分類なし（1 段のホイール）
    record Skill(String name, double cooldown, String group) {}
    record Boss(String key, String mob, String name, List<Skill> skills) {}

    static Settings load(File file) throws IOException, InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(file);
        double gap = number(yaml.get("follow-max-gap"), "follow-max-gap", true);
        double range = number(yaml.get("look-range"), "look-range", false);
        ConfigurationSection section = yaml.getConfigurationSection("bosses");
        if (section == null || section.getKeys(false).isEmpty()) {
            throw new IllegalArgumentException("bosses を1件以上指定してください");
        }
        Map<String, Boss> bosses = new LinkedHashMap<>();
        for (String key : section.getKeys(false)) {
            if (!key.matches("[a-z0-9_-]+")) {
                throw new IllegalArgumentException("bosses のキーは英小文字・数字・_-を使用してください: " + key);
            }
            ConfigurationSection boss = section.getConfigurationSection(key);
            if (boss == null) throw new IllegalArgumentException("bosses." + key + " が不正です");
            String mob = text(boss.get("mob"), key + ".mob");
            String name = text(boss.get("name"), key + ".name");
            List<?> entries = boss.getList("skills");
            if (entries == null || entries.isEmpty() || entries.size() > 32) {
                throw new IllegalArgumentException(key + ".skills は1〜32件で指定してください");
            }
            List<Skill> skills = new ArrayList<>();
            for (Object entry : entries) {
                if (!(entry instanceof Map<?, ?> skill)) {
                    throw new IllegalArgumentException(key + ".skills の項目が不正です");
                }
                skills.add(new Skill(text(skill.get("name"), key + ".skills.name"),
                        number(skill.get("cd"), key + ".skills.cd", true),
                        skill.get("group") instanceof String group ? group.strip() : ""));
            }
            bosses.put(key.toLowerCase(Locale.ROOT), new Boss(key, mob, name, List.copyOf(skills)));
        }
        return new Settings(gap, range, Collections.unmodifiableMap(bosses));
    }

    private static String text(Object value, String path) {
        if (!(value instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException(path + " は空でない文字列にしてください");
        }
        return text;
    }

    private static double number(Object value, String path, boolean allowZero) {
        if (!(value instanceof Number number)) throw new IllegalArgumentException(path + " は数値にしてください");
        double result = number.doubleValue();
        if (!Double.isFinite(result) || (allowZero ? result < 0 : result <= 0)) {
            throw new IllegalArgumentException(path + " は有限の" + (allowZero ? "0以上" : "正") + "の数値にしてください");
        }
        return result;
    }
}
