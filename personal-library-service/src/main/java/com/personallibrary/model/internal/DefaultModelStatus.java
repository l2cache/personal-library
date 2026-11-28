package com.personallibrary.model.internal;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.personallibrary.model.Effort;
import com.personallibrary.model.ModelCapabilities;
import com.personallibrary.model.ModelCatalog;
import com.personallibrary.model.ModelProperties;
import com.personallibrary.model.ModelRole;
import com.personallibrary.model.ModelStatus;
import com.personallibrary.model.ModelsOverview;

@Component
class DefaultModelStatus implements ModelStatus {

    private final VendorRegistry vendors;
    private final ModelProperties properties;
    private final ModelCatalog catalog;
    private final String profile;

    DefaultModelStatus(VendorRegistry vendors, ModelProperties properties, ModelCatalog catalog,
            @Value("${personal-library.model-profile:default}") String profile) {
        this.vendors = vendors;
        this.properties = properties;
        this.catalog = catalog;
        this.profile = profile;
    }

    @Override
    public ModelsOverview overview() {
        List<ModelsOverview.VendorInfo> vendorViews = vendors.status().stream()
                .map(v -> new ModelsOverview.VendorInfo(v.key(), v.credentialsPresent(),
                        v.roles().stream().map(r -> new ModelsOverview.RoleAvailability(r.role().key(), r.available()))
                                .toList()))
                .toList();
        List<ModelsOverview.RoleSwitchInfo> switches = properties.roles().entrySet().stream()
                .filter(e -> e.getValue().vendor() != null)
                .map(e -> new ModelsOverview.RoleSwitchInfo(e.getKey(), e.getValue().vendor(), e.getValue().model()))
                .toList();
        List<ModelsOverview.SubstitutionInfo> substitutions = properties.substitutions().entrySet().stream()
                .map(e -> new ModelsOverview.SubstitutionInfo(e.getKey(), e.getValue().vendor(),
                        e.getValue().model(), vendors.known(e.getKey()) && !vendors.hasCredentials(e.getKey())))
                .toList();
        List<ModelsOverview.CatalogModelInfo> models = catalog.all().stream().map(DefaultModelStatus::view).toList();
        return new ModelsOverview(profile, properties.strictVendors(), vendorViews, switches, substitutions, models);
    }

    private static ModelsOverview.CatalogModelInfo view(ModelCapabilities c) {
        return new ModelsOverview.CatalogModelInfo(c.vendor(), c.model(),
                c.roles().stream().map(ModelRole::key).sorted().toList(), c.supportsEffort(),
                c.effortLevels().stream().sorted().map(Effort::key).toList(), c.supportsTemperature(),
                c.contextWindow(), c.structuredOutput(), c.tools(), c.dimensions());
    }
}
