package jp.vemi.mirel.foundation.web.api.organization;

import java.util.List;
import java.util.Optional;
import jp.vemi.mirel.foundation.organization.model.CompanySettings;
import jp.vemi.mirel.foundation.organization.repository.CompanySettingsRepository;
import jp.vemi.mirel.foundation.organization.service.CompanySettingsReadService;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ExistingTypesTest {
    private final CompanySettingsRepository repo = mock(CompanySettingsRepository.class);
    private final CompanySettingsReadService service = new CompanySettingsReadService(repo);

    @Test void existingRepositoryAndDto() {
        var entity = new CompanySettings();
        entity.setCurrencyCode("EUR");
        when(repo.findByOrganizationId("X")).thenReturn(List.of(entity));
        var result = service.findByOrganizationId("X");
        assertEquals(1, result.size());
        assertEquals("EUR", result.get(0).getCurrencyCode());
    }

    @Test void absentPeriod() {
        when(repo.findByOrganizationIdAndPeriodCode("X", "2026")).thenReturn(Optional.empty());
        assertTrue(service.findByOrganizationIdAndPeriodCode("X", "2026").isEmpty());
        verify(repo).findByOrganizationIdAndPeriodCode("X", "2026");
    }
}
