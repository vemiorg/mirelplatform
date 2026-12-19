package jp.vemi.mirel.foundation.web.api.organization;

import jp.vemi.mirel.foundation.organization.dto.*;
import jp.vemi.mirel.foundation.organization.service.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

class BaselineTest {
    final CompanySettingsService company = mock(CompanySettingsService.class);
    final OrganizationSettingsService organization = mock(OrganizationSettingsService.class);
    final UserOrganizationService membership = mock(UserOrganizationService.class);
    final org.springframework.test.web.servlet.MockMvc settings = standaloneSetup(
            new OrganizationSettingsController(company, organization)).build();

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void company(boolean empty) throws Exception {
        ReadContract.list(settings, "company.list", company, CompanySettingsDto.class,
                CompanySettingsService::findByOrganizationId, empty);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void organization(boolean empty) throws Exception {
        ReadContract.list(settings, "organization.list", organization, OrganizationSettingsDto.class,
                OrganizationSettingsService::findByOrganizationId, empty);
    }

    @ParameterizedTest @ValueSource(booleans = {true, false})
    void membership(boolean empty) throws Exception {
        var mvc = standaloneSetup(new UserOrganizationController(membership)).build();
        ReadContract.list(mvc, "membership.list", membership, UserOrganizationDto.class,
                UserOrganizationService::findByUserId, empty);
    }

    @ParameterizedTest @ValueSource(ints = {400, 404, 200})
    void period(int status) throws Exception {
        ReadContract.period(settings, "organization.period", organization, OrganizationSettingsDto.class,
                OrganizationSettingsService::findByOrganizationIdAndPeriodCode, status);
    }
}
