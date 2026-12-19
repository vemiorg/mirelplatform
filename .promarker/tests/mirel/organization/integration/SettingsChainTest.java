package jp.vemi.mirel.foundation.web.api.organization;

import jp.vemi.mirel.foundation.organization.model.*;
import jp.vemi.mirel.foundation.organization.repository.*;
import jp.vemi.mirel.foundation.organization.service.*;
import java.util.Map;
import java.util.Set;
import java.util.Arrays;
import java.util.stream.Collectors;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.*;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.hamcrest.Matchers.containsInAnyOrder;

class SettingsChainTest {
    private static final String URL = "/api/admin/organizations/A/settings";
    private static SessionFactory db;
    private Session session;
    private MockMvc mvc;

    @BeforeAll static void init() {
        db = new Configuration()
            .addAnnotatedClass(CompanySettings.class)
            .addAnnotatedClass(OrganizationSettings.class)
            .setProperty("hibernate.connection.url", "jdbc:h2:mem:settings;MODE=PostgreSQL")
            .setProperty("hibernate.hbm2ddl.auto", "create-drop")
            .setProperty("hibernate.hbm2ddl.halt_on_error", "true")
            .buildSessionFactory();
        db.inTransaction(s -> {
            for (String id : new String[]{"A", "B"}) {
                for (String period : new String[]{"Q1", "Q2"}) {
                    var company = new CompanySettings();
                    company.setId(id + period);
                    company.setOrganizationId(id);
                    company.setPeriodCode(period);
                    company.setCurrencyCode(id.equals("B") ? "EUR" : period.equals("Q2") ? "USD" : "JPY");
                    company.setFiscalYearStart(9);
                    company.setTimezone("Asia/Tokyo");
                    company.setLocale("ja_JP");
                    company.setCreateUserId("hidden");
                    s.persist(company);
                }
                var org = new OrganizationSettings();
                org.setId(id);
                org.setOrganizationId(id);
                org.setPeriodCode("Q1");
                org.setRequireApproval(false);
                org.setAllowFlexibleSchedule(true);
                org.setMaxMemberCount(id.equals("A") ? 30 : 100);
                org.setExtendedSettings(Map.of("sample", 123));
                s.persist(org);
            }
        });
    }

    @BeforeEach void connect() {
        session = db.openSession();
        session.beginTransaction();
        var repos = new JpaRepositoryFactory(session);
        var company = new CompanySettingsReadService(repos.getRepository(CompanySettingsReadRepository.class));
        var org = new OrganizationSettingsReadService(repos.getRepository(OrganizationSettingsReadRepository.class));
        mvc = standaloneSetup(new OrganizationSettingsQueryController(company, org)).build();
    }

    @AfterEach void close() {
        if (session.getTransaction().isActive()) session.getTransaction().rollback();
        session.close();
    }

    @AfterAll static void finish() {
        if (db != null) db.close();
    }

    @Test void twoPeriodsOnlyForSelectedOrganization() throws Exception {
        mvc.perform(get(URL + "/company").accept("application/json"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[*].id", containsInAnyOrder("AQ1", "AQ2")))
            .andExpect(jsonPath("$[*].currencyCode", containsInAnyOrder("JPY", "USD")));
    }

    @Test void periodUsesBothKeysAndOnlySevenPublicFields() throws Exception {
        mvc.perform(get(URL + "/company/period").param("periodCode","Q2").accept("application/json"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(7))
            .andExpect(jsonPath("$.id").value("AQ2"))
            .andExpect(jsonPath("$.organizationId").value("A"))
            .andExpect(jsonPath("$.periodCode").value("Q2"))
            .andExpect(jsonPath("$.currencyCode").value("USD"))
            .andExpect(jsonPath("$.timezone").value("Asia/Tokyo"))
            .andExpect(jsonPath("$.locale").value("ja_JP"))
            .andExpect(jsonPath("$.fiscalYearStart").value(9))
            .andExpect(jsonPath("$.createUserId").doesNotExist());
    }

    @Test void organizationProjectionPreservesJsonAndFlags() throws Exception {
        mvc.perform(get(URL).accept("application/json")).andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].length()").value(7))
            .andExpect(jsonPath("$[0].id").value("A"))
            .andExpect(jsonPath("$[0].organizationId").value("A"))
            .andExpect(jsonPath("$[0].periodCode").value("Q1"))
            .andExpect(jsonPath("$[0].maxMemberCount").value(30))
            .andExpect(jsonPath("$[0].requireApproval").value(false))
            .andExpect(jsonPath("$[0].allowFlexibleSchedule").value(true))
            .andExpect(jsonPath("$[0].extendedSettings.sample").value(123));
    }

    @Test void emptyList() throws Exception {
        mvc.perform(get("/api/admin/organizations/C/settings/company").accept("application/json"))
            .andExpect(status().isOk()).andExpect(content().string("[]"));
    }

    @Test void absentPeriod() throws Exception {
        mvc.perform(get(URL + "/company/period").param("periodCode","Q3").accept("application/json"))
            .andExpect(status().isNotFound());
    }

    @Test void repositoriesExposeOnlySelectedQueries() {
        assertEquals(Set.of("findByOrganizationId", "findByOrganizationIdAndPeriodCode"),
            names(CompanySettingsReadRepository.class));
        assertEquals(Set.of("findByOrganizationId"), names(OrganizationSettingsReadRepository.class));
    }

    private Set<String> names(Class<?> type) {
        return Arrays.stream(type.getMethods()).map(m -> m.getName()).collect(Collectors.toSet());
    }
}
