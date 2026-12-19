import java.util.List;
import java.util.Set;
import jp.vemi.mirel.apps.mste.application.feature.EditorFeatures;
import jp.vemi.mirel.apps.mste.application.feature.GenerationFeatures;
import jp.vemi.mirel.foundation.abst.dao.entity.FeatureFlag;
import jp.vemi.mirel.foundation.abst.dao.repository.FeatureFlagRepository;
import jp.vemi.mirel.foundation.context.ExecutionContext;
import jp.vemi.mirel.foundation.featureflag.service.FeatureVisibilityService;
import jp.vemi.mirel.foundation.web.api.admin.dto.FeatureFlagDto;
import jp.vemi.mirel.foundation.web.api.admin.service.FeatureFlagService;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.Test;
import org.junit.platform.launcher.core.*;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.test.util.ReflectionTestUtils;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;
import static org.mockito.Mockito.*;

public class VisibilityTest {
    final ExecutionContext context = mock(ExecutionContext.class);
    final FeatureFlagService flags = mock(FeatureFlagService.class);
    final FeatureVisibilityService visibility = new FeatureVisibilityService(context, flags);

    private void request(String user, String tenant) {
        when(context.getCurrentUserId()).thenReturn(user);
        when(context.getCurrentTenantId()).thenReturn(tenant);
    }

    private static FeatureFlagDto dto(String app, String key) {
        return FeatureFlagDto.builder().applicationId(app).featureKey(key).build();
    }

    @Test void emptyContextDoesNotInvokeTheCatalog() {
        for (String empty : new String[]{null,""," "}) {
            request(empty,"tenant");
            assertTrue(visibility.visibleKeys("promarker").isEmpty());
            request("user",empty);
            assertTrue(visibility.visibleKeys("promarker").isEmpty());
            request("user","tenant");
            assertTrue(visibility.visibleKeys(empty).isEmpty());
        }
        verifyNoInteractions(flags);
    }

    @Test void oneLookupUsesActualIdentityAndReturnsOnlySelectedKeys() {
        request("alice","east");
        var basic = dto("promarker","promarker.basic_generation");
        when(flags.getAvailableFeaturesForApplication("promarker","alice","east")).thenReturn(
            List.of(basic, basic, dto("other","promarker.multi_file_generation"),
                    dto("promarker","promarker.unknown"), dto("promarker",null)));
        var result = new GenerationFeatures(visibility).current();
        assertEquals(new GenerationFeatures.View(true,false), result);
        verify(flags).getAvailableFeaturesForApplication("promarker","alice","east");
        verifyNoMoreInteractions(flags);
    }

    @Test void tenantSwitchDoesNotReuseResults() {
        request("alice","east");
        when(flags.getAvailableFeaturesForApplication("promarker","alice","east"))
            .thenReturn(List.of(dto("promarker","promarker.stencil_editor")));
        var editor = new EditorFeatures(visibility);
        assertEquals(new EditorFeatures.View(true,false),editor.current());
        request("alice","west");
        assertEquals(new EditorFeatures.View(false,false),editor.current());
        verify(flags).getAvailableFeaturesForApplication("promarker","alice","west");
    }

    @Test void errorsAreNotTreatedAsEmptyResults() {
        request("alice","east");
        when(flags.getAvailableFeaturesForApplication("promarker","alice","east"))
            .thenThrow(new IllegalStateException("catalog unavailable"));
        assertThrows(IllegalStateException.class, () -> new EditorFeatures(visibility).current());
    }

    private static FeatureFlag flag(String app,String key,boolean enabled) {
        var f = new FeatureFlag();
        f.setId(key);
        f.setFeatureName(key);
        f.setApplicationId(app);
        f.setFeatureKey(key);
        f.setEnabledByDefault(enabled);
        return f;
    }

    @Test void productServiceAndRepositoryWithH2() {
        try (var db = new Configuration().addAnnotatedClass(FeatureFlag.class)
                .setProperty("hibernate.connection.url","jdbc:h2:mem:visibility;MODE=PostgreSQL")
                .setProperty("hibernate.hbm2ddl.auto","create-drop")
                .setProperty("hibernate.hbm2ddl.halt_on_error","true")
                .buildSessionFactory()) {
            db.inTransaction(session -> {
                session.persist(flag("promarker","promarker.basic_generation",true));
                var multi = flag("promarker","promarker.multi_file_generation",false);
                multi.setEnabledForUserIds("alice");
                session.persist(multi);
                var editor = flag("promarker","promarker.stencil_editor",false);
                editor.setEnabledForTenantIds("east");
                session.persist(editor);
                var deleted = flag("promarker","promarker.custom_stencil_upload",true);
                deleted.setDeleteFlag(true);
                session.persist(deleted);
                session.persist(flag("mirelplatform","themes_switcher",true));
            });
            db.inTransaction(session -> {
                var product = new FeatureFlagService();
                ReflectionTestUtils.setField(product, "featureFlagRepository",
                    new JpaRepositoryFactory(session).getRepository(FeatureFlagRepository.class));
                var service = new FeatureVisibilityService(context,product);
                request("alice","east");
                assertEquals(Set.of("promarker.basic_generation", "promarker.stencil_editor",
                        "promarker.multi_file_generation"),service.visibleKeys("promarker"));
                assertEquals(new EditorFeatures.View(true,false),new EditorFeatures(service).current());
                request("bob","west");
                assertEquals(new GenerationFeatures.View(true,false),new GenerationFeatures(service).current());
                assertEquals(new EditorFeatures.View(false,false),new EditorFeatures(service).current());
                assertEquals(Set.of("themes_switcher"),service.visibleKeys("mirelplatform"));
            });
        }
    }

    public static void main(String[] args) {
        var listener = new SummaryGeneratingListener();
        LauncherFactory.create().execute(LauncherDiscoveryRequestBuilder.request()
                .selectors(selectClass(VisibilityTest.class)).build(), listener);
        var result = listener.getSummary();
        result.printFailuresTo(new java.io.PrintWriter(System.out, true));
        System.out.printf("JUnit %d/%d passed%n",result.getTestsSucceededCount(),result.getTestsFoundCount());
        if (result.getTotalFailureCount()!=0 || result.getTestsSucceededCount()!=5
                || result.getTestsFoundCount()!=5) System.exit(1);
    }
}
