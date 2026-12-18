package io.pfaulabs.jakiri.gradle;

import io.pfaulabs.jakiri.api.Configuration;
import java.util.List;
import java.util.TreeMap;
import javax.inject.Inject;
import org.gradle.api.Action;
import org.gradle.api.NamedDomainObjectContainer;
import org.gradle.api.model.ObjectFactory;
import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;
import org.jspecify.annotations.Nullable;

/**
 * Settings DSL extension configured as {@code jakiri { ... }} in {@code settings.gradle(.kts)}.
 */
public abstract class JakiriExtension {
    private final NamedDomainObjectContainer<JakiriRuleConfig> rules;

    @SuppressWarnings("InjectOnConstructorOfAbstractClass")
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

    public abstract ListProperty<String> getDisableModels();

    public abstract ListProperty<String> getModelsFiles();

    public abstract Property<String> getMetaAnnotations();

    public abstract Property<String> getMaxHeapSize();

    public NamedDomainObjectContainer<JakiriRuleConfig> getRules() {
        return rules;
    }

    public void rules(Action<? super NamedDomainObjectContainer<JakiriRuleConfig>> action) {
        action.execute(rules);
    }

    @Nullable Configuration toApiConfiguration() {
        var ruleMap = new TreeMap<String, Boolean>();
        for (var rc : rules) {
            var enabled = rc.getEnabled().getOrNull();
            if (enabled != null) {
                ruleMap.put(rc.getName(), enabled);
            }
        }
        var cfg = Configuration.builder()
                .profile(getProfile().getOrNull())
                .ignoreProfiles(getIgnoreProfiles().getOrElse(List.of()))
                .only(getOnly().getOrElse(List.of()))
                .ignore(getIgnore().getOrElse(List.of()))
                .exclude(getExclude().getOrElse(List.of()))
                .excludePaths(getExcludePaths().getOrElse(List.of()))
                .ruleEnabled(ruleMap)
                .disableModels(getDisableModels().getOrElse(List.of()))
                .modelFiles(getModelsFiles().getOrElse(List.of()))
                .metaAnnotations(getMetaAnnotations().getOrNull())
                .build();
        return cfg.isEmpty() ? null : cfg;
    }
}
