/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.internal.aws.tasks;

import groovy.json.JsonSlurper;
import org.gradle.api.Action;
import org.gradle.api.Task;
import org.gradle.api.tasks.compile.JavaCompile;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Restores the properties that micronaut-docs-asciidoc-config-props leaves out of {@code config-properties.adoc}.
 *
 * <p>That annotation processor documents each property path once, under the first type that declares it. Types that
 * share a prefix, such as the Apache HttpClient 4.x and 5.x builders under {@code aws.apache-client}, then lose the
 * properties they have in common, and a type with no other properties loses its whole table, which the guide
 * includes by name. {@code spring-configuration-metadata.json}, written by the same compilation, lists every property
 * of every type, so the tables are written again from it.</p>
 */
public class CompleteConfigurationPropertiesAction implements Action<Task> {

    @Override
    public void execute(Task task) {
        Path metaInf = ((JavaCompile) task).getDestinationDirectory().get().getAsFile().toPath().resolve("META-INF");
        Path metadata = metaInf.resolve("spring-configuration-metadata.json");
        Path adoc = metaInf.resolve("config-properties.adoc");
        if (!Files.exists(metadata) || !Files.exists(adoc)) {
            return;
        }
        try {
            Files.writeString(adoc, render(metadata), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static String render(Path metadata) {
        Map<String, List<Map<String, String>>> json =
            (Map<String, List<Map<String, String>>>) new JsonSlurper().parse(metadata.toFile(), "UTF-8");

        // The groups are sorted by prefix, which is the order of the tables
        Map<String, List<Map<String, String>>> propertiesByType = new LinkedHashMap<>();
        for (Map<String, String> group : json.getOrDefault("groups", List.of())) {
            propertiesByType.put(group.get("type"), new ArrayList<>());
        }
        for (Map<String, String> property : json.getOrDefault("properties", List.of())) {
            propertiesByType.computeIfAbsent(property.get("sourceType"), type -> new ArrayList<>()).add(property);
        }

        StringBuilder out = new StringBuilder();
        propertiesByType.forEach((type, properties) -> {
            if (!properties.isEmpty()) {
                renderTable(out, type, properties);
            }
        });
        return out.toString();
    }

    private static void renderTable(StringBuilder out, String type, List<Map<String, String>> properties) {
        out.append("\n++++\n<a id=\"").append(type).append("\" href=\"#").append(type).append("\">&#128279;</a>\n++++\n")
            .append(".Configuration Properties for api:").append(type).append("[]\n")
            .append("|===\n|Property |Type |Description |Default value\n");
        for (Map<String, String> property : properties) {
            String propertyType = property.get("type");
            String name = property.get("name");
            if (propertyType == null || propertyType.equals(type) || name.contains("..")) {
                continue;
            }
            if (propertyType.startsWith("io.micronaut")) {
                propertyType = "api:" + propertyType + "[]";
            }
            out.append("\n| `+").append(name).append("+`\n|").append(propertyType)
                .append("\n|").append(property.getOrDefault("description", "").trim())
                .append("\n|").append(property.getOrDefault("defaultValue", ""))
                .append("\n\n");
        }
        out.append("\n|===\n<<<");
    }
}
