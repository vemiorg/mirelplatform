package jp.vemi.mirel.foundation.featureflag.service;

import java.util.Set;
import java.util.stream.Collectors;
import jp.vemi.mirel.foundation.context.ExecutionContext;
import jp.vemi.mirel.foundation.web.api.admin.service.FeatureFlagService;
import org.springframework.stereotype.Service;

/** 現在の利用者とテナントに表示する機能キーをアプリ単位で取得する。 */
@Service
public class FeatureVisibilityService {
    private final ExecutionContext context;
    private final FeatureFlagService flags;

    public FeatureVisibilityService(ExecutionContext context, FeatureFlagService flags) {
        this.context = context;
        this.flags = flags;
    }

    public Set<String> visibleKeys(String applicationId) {
        String userId = context.getCurrentUserId();
        String tenantId = context.getCurrentTenantId();
        if (applicationId == null || applicationId.isBlank()
                || userId == null || userId.isBlank() || tenantId == null || tenantId.isBlank()) {
            return Set.of();
        }
        return flags.getAvailableFeaturesForApplication(applicationId, userId, tenantId).stream()
                .filter(flag -> applicationId.equals(flag.getApplicationId()))
                .map(flag -> flag.getFeatureKey())
                .filter(key -> key != null && !key.isBlank())
                .collect(Collectors.toUnmodifiableSet());
    }
}
