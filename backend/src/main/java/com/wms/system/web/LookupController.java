package com.wms.system.web;

import com.wms.common.i18n.Messages;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AssignableTypeFilter;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * GET /api/v1/lookups/enums: every domain enum with its values and labels in the request language.
 * Labels come from enum.VALUE keys in messages_*.properties, shared across enums.
 */
@RestController
@RequestMapping("/api/v1/lookups")
public class LookupController {

    public record Option(String value, String label) {
    }

    private final Messages messages;
    private final Map<String, Class<? extends Enum<?>>> enums;

    public LookupController(Messages messages) {
        this.messages = messages;
        this.enums = scanDomainEnums();
    }

    @GetMapping("/enums")
    public Map<String, List<Option>> enums() {
        Map<String, List<Option>> out = new LinkedHashMap<>();
        enums.forEach((name, type) -> out.put(name, Arrays.stream(type.getEnumConstants())
                .map(c -> new Option(c.name(), messages.get("enum." + c.name())))
                .toList()));
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Class<? extends Enum<?>>> scanDomainEnums() {
        var scanner = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(
                    org.springframework.beans.factory.annotation.AnnotatedBeanDefinition beanDefinition) {
                return true;
            }
        };
        scanner.addIncludeFilter(new AssignableTypeFilter(Enum.class));
        Map<String, Class<? extends Enum<?>>> found = new java.util.TreeMap<>();
        for (BeanDefinition bd : scanner.findCandidateComponents("com.wms")) {
            if (!bd.getBeanClassName().contains(".domain.")) {
                continue;
            }
            try {
                Class<?> type = Class.forName(bd.getBeanClassName());
                found.put(type.getSimpleName(), (Class<? extends Enum<?>>) type);
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
            }
        }
        return found;
    }
}
