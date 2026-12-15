package io.github.onemorelint.jakiri.gradle;

import io.github.onemorelint.jakiri.api.Configuration;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.inject.Inject;
import org.gradle.api.Action;
import org.gradle.api.NamedDomainObjectContainer;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;

/**
 * Settings DSL extension configured as {@code jakiri { ... }} in {@code settings.gradle(.kts)}.
 */
public abstract class JakiriExtension {
    private final NamedDomainObjectContainer<JakiriRuleConfig> rules;

    @Inject
    public JakiriExtension(ObjectFactory objects) {
        this.rules = objects.domainObjectContainer(JakiriRuleConfig.class);
    }

    public abstract Property<String> getProfile();

    public abstract ListProperty<String> getOnly();

    public abstract ListProperty<String> getIgnore();

    public abstract ListProperty<String> getExclude();

    public abstract ListProperty<String> getExcludePaths();

    public NamedDomainObjectContainer<JakiriRuleConfig> getRules() {
        return rules;
    }

    public void rules(Action<? super NamedDomainObjectContainer<JakiriRuleConfig>> action) {
        action.execute(rules);
    }

    Configuration toApiConfiguration() {
        Map<String, Boolean> ruleMap = new TreeMap<>();
        for (JakiriRuleConfig rc : rules) {
            Boolean en = rc.getEnabled().getOrNull();
            if (en != null) {
                ruleMap.put(rc.getName(), en);
            }
        }
        String prof = getProfile().getOrNull();
        List<String> only = getOnly().getOrElse(List.of());
        List<String> ignore = getIgnore().getOrElse(List.of());
        List<String> exclude = getExclude().getOrElse(List.of());
        List<String> excludePaths = getExcludePaths().getOrElse(List.of());
        if (prof == null && only.isEmpty() && ignore.isEmpty() && exclude.isEmpty()
                && excludePaths.isEmpty() && ruleMap.isEmpty()) {
            return null;
        }
        return new Configuration(prof, only, ignore, exclude, excludePaths, ruleMap);
    }
}
