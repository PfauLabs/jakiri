package io.pfaulabs.jakiri.gradle;

import io.pfaulabs.jakiri.api.Configuration;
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

    public abstract ListProperty<String> getIgnoreProfiles();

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
        var cfg = new Configuration(
                getProfile().getOrNull(),
                getIgnoreProfiles().getOrElse(List.of()),
                getOnly().getOrElse(List.of()),
                getIgnore().getOrElse(List.of()),
                getExclude().getOrElse(List.of()),
                getExcludePaths().getOrElse(List.of()),
                ruleMap
        );
        return cfg.isEmpty() ? null : cfg;
    }
}
