package com.strife.quest.engine;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

/**
 * REACH 目标的区域表（任务域）：直接读同一份 DataGen 产物 {@code strife_places/*.json}，不 import {@code world} 包（03 §2
 * 依赖链禁止 quest → world 横向依赖）。判定采用水平半径（与 {@code world/Places#placeAt} 同语义）。
 */
public final class ReachRegions {

    public record Region(String id, String dimension, double x, double z, double radius) {

        public boolean contains(String dim, double px, double pz) {
            if (radius <= 0 || !dimension.equals(dim)) {
                return false;
            }
            double dx = px - x;
            double dz = pz - z;
            return dx * dx + dz * dz <= radius * radius;
        }
    }

    private ReachRegions() {}

    public static List<Region> load(ResourceManager resources) {
        List<Region> result = new ArrayList<>();
        for (ResourceLocation id :
                resources
                        .listResources("strife_places", rl -> rl.getPath().endsWith(".json"))
                        .keySet()) {
            Optional<Resource> resource = resources.getResource(id);
            if (resource.isEmpty()) {
                continue;
            }
            try (var reader =
                    new InputStreamReader(resource.get().open(), StandardCharsets.UTF_8)) {
                JsonObject json = JsonParser.parseReader(reader).getAsJsonObject();
                result.add(fromJson(json));
            } catch (Exception e) {
                throw new IllegalStateException("REACH 区域产物解析失败 " + id + ": " + e.getMessage(), e);
            }
        }
        result.sort((a, b) -> a.id().compareTo(b.id()));
        return List.copyOf(result);
    }

    public static Region fromJson(JsonObject json) {
        String id = json.get("id").getAsString();
        String dimension = json.get("dimension").getAsString();
        double x = json.get("x").getAsDouble();
        double z = json.get("z").getAsDouble();
        double radius = json.get("radius").getAsDouble();
        return new Region(id, dimension, x, z, radius);
    }

    /** 给定坐标命中的全部区域 ID（升序、去重）。 */
    public static List<String> matchingIds(List<Region> regions, String dim, double px, double pz) {
        return regions.stream()
                .filter(r -> r.contains(dim, px, pz))
                .map(Region::id)
                .distinct()
                .sorted()
                .toList();
    }
}
