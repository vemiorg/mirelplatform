package jp.vemi.mirel.apps.mste.domain.service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.lang.reflect.Proxy;
import jp.vemi.framework.config.StorageConfig;
import jp.vemi.mirel.apps.mste.domain.dao.entity.MsteStencil;
import jp.vemi.mirel.apps.mste.domain.dao.repository.MsteStencilRepository;
import jp.vemi.mirel.apps.mste.domain.dto.*;
import jp.vemi.ste.domain.engine.StencilSource;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real PostgreSQL only, using an explicitly isolated, freshly migrated disposable fixture. */
@EnabledIfEnvironmentVariable(named="MIREL_EDITOR_TEST_DATABASE", matches="disposable")
class JdbcStencilRevisionAuthorityTest {
    @TempDir Path temp;
    static DriverManagerDataSource dataSource() {
        String url=System.getenv("MIREL_EDITOR_TEST_URL");
        if (url==null || !url.matches("jdbc:postgresql://(?:127\\.0\\.0\\.1|172\\.17\\.0\\.[0-9]{1,3}):[0-9]+/mirel_durable_fixture"))
            throw new IllegalStateException("Disposable local fixture only");
        return new DriverManagerDataSource(url,"postgres",System.getenv("MIREL_EDITOR_TEST_PASSWORD"));
    }
    static String id() { return "/fixture/"+UUID.randomUUID(); }
    static SaveStencilParameter request(String id,String value) {
        var request=new SaveStencilParameter(); request.setStencilId(id); request.setConfig(new StencilConfigDto());
        var yaml=new StencilFileDto(); yaml.setPath("stencil-settings.yml");
        yaml.setContent("# 🧪 keep\nstencil: {config: {id: "+id+", name: Durable, serial: 250913A}}");
        var file=new StencilFileDto(); file.setPath("files/nested/hello.ftl"); file.setContent(value);
        request.setFiles(List.of(yaml,file)); return request;
    }
    // A real write in the same JdbcTemplate transaction substitutes the legacy metadata repository
    // in this narrow test. This is not a substitute for the full Spring/JPA HTTP integration gate.
    static MsteStencilRepository registry(JdbcTemplate db,Runnable beforeWrite) {
        return (MsteStencilRepository)Proxy.newProxyInstance(MsteStencilRepository.class.getClassLoader(),
                new Class<?>[]{MsteStencilRepository.class}, (proxy,method,args) -> {
            if (method.getName().equals("existsById")) return Boolean.TRUE.equals(db.queryForObject(
                    "select exists(select 1 from fixture_registry where id=?)",Boolean.class,args[0]));
            if (method.getName().equals("saveAndFlush") || method.getName().equals("save")) {
                beforeWrite.run(); var item=(MsteStencil)args[0];
                db.update("insert into fixture_registry(id,name) values (?,?) on conflict(id) do update set name=excluded.name",
                        item.getStencilCd(),item.getStencilName()); return item;
            }
            throw new UnsupportedOperationException(method.getName());
        });
    }
    static JdbcStencilRevisionAuthority authority(DriverManagerDataSource ds,Runnable beforeWrite) {
        var db=new JdbcTemplate(ds);
        return new JdbcStencilRevisionAuthority(db,new DataSourceTransactionManager(ds),registry(db,beforeWrite),2097152);
    }
    static StencilRevisionStore store(DriverManagerDataSource ds,JdbcStencilRevisionAuthority authority) {
        var store=new StencilRevisionStore(registry(new JdbcTemplate(ds),()->{}),new TransactionTemplate(new DataSourceTransactionManager(ds)));
        ReflectionTestUtils.setField(store,"durable",authority);return store;
    }
    static String text(StencilSource source,String path) throws Exception {
        return new String(source.files().get(path).getContentAsByteArray(),StandardCharsets.UTF_8);
    }
    static StencilSource source(String id,String serial,JdbcStencilRevisionAuthority authority) throws Exception {
        return StencilSource.resolve(id,serial,new PathMatchingResourcePatternResolver(),authority);
    }
    @Test void editorRevisionSurvivesDifferentInstanceStorageAndRestore() throws Exception {
        String id=id();var ds=dataSource();var first=authority(ds,()->{});String serial;
        try(var config=mockStatic(StorageConfig.class)) {
            config.when(StorageConfig::getUserStencilDir).thenReturn(temp.resolve("instance-one").toString());
            config.when(StorageConfig::getStandardStencilDir).thenReturn(temp.resolve("standard").toString());
            config.when(StorageConfig::getSamplesStencilDir).thenReturn("classpath:/promarker/stencil/samples");
            serial=store(ds,first).save(request(id,"immutable revision"));
        }
        var second=authority(dataSource(),()->{});
        try(var config=mockStatic(StorageConfig.class)) {
            config.when(StorageConfig::getStorageDir).thenReturn(temp.resolve("output").toString());
            config.when(StorageConfig::getUserStencilDir).thenReturn(temp.resolve("instance-two").toString());
            config.when(StorageConfig::getStandardStencilDir).thenReturn(temp.resolve("standard").toString());
            config.when(StorageConfig::getSamplesStencilDir).thenReturn("classpath:/promarker/stencil/samples");
            assertEquals(List.of(serial),StencilSource.versions(id,new PathMatchingResourcePatternResolver(),second));
            assertEquals("immutable revision",text(source(id,serial,second),"files/nested/hello.ftl"));
            assertTrue(text(source(id,serial,second),StencilSource.SETTINGS).contains(serial));
            String empty=store(dataSource(),second).save(request(id,""));
            assertNotEquals(serial,empty);assertEquals("",text(source(id,empty,first),"files/nested/hello.ftl"));
            var restore=request(id,text(source(id,serial,first),"files/nested/hello.ftl"));
            String restored=store(ds,first).save(restore);
            assertNotEquals(empty,restored);assertNotEquals(serial,restored);
            assertEquals("immutable revision",text(source(id,restored,second),"files/nested/hello.ftl"));
            assertEquals("immutable revision",text(source(id,serial,second),"files/nested/hello.ftl"));
            assertThrows(java.io.FileNotFoundException.class,()->source(id,"991231Z",second));
            assertEquals(3,second.catalog().stream().filter(r->r.id().equals(id)).count());

            var editor=new StencilEditorServiceImp();
            ReflectionTestUtils.setField(editor,"durable",second);
            ReflectionTestUtils.setField(editor,"storageService",mock(jp.vemi.framework.storage.StorageService.class));
            var result=editor.loadStencil(jp.vemi.mirel.foundation.web.api.dto.ApiRequest.<LoadStencilParameter>builder()
                    .model(LoadStencilParameter.builder().stencilId(id).serial(restored).build()).build());
            assertTrue(result.getErrors()==null||result.getErrors().isEmpty(),String.valueOf(result.getErrors()));
            assertEquals(3,result.getData().getVersions().size());
            assertEquals("immutable revision",result.getData().getFiles().stream()
                    .filter(file->file.getPath().equals("files/nested/hello.ftl")).findFirst().orElseThrow().getContent());
            var engine=jp.vemi.ste.domain.engine.TemplateEngineProcessor.create(
                    jp.vemi.ste.domain.context.SteContext.newSteContext(Map.of("stencilCanonicalName",id,"serialNo",restored)),
                    new PathMatchingResourcePatternResolver(),second);
            Path resultDir=Path.of(engine.execute());
            assertEquals("immutable revision",java.nio.file.Files.readString(resultDir.resolve("nested/hello")));
        }
    }
    @Test void twoInstancesNeverReuseSerialAndRegistryFailureRollsBack() throws Exception {
        String id=id();var a=authority(dataSource(),()->{});var b=authority(dataSource(),()->{});
        var start=new CountDownLatch(1);
        try(var workers=Executors.newVirtualThreadPerTaskExecutor()) {
            var one=workers.submit(()->{start.await();return store(dataSource(),a).save(request(id,"first"));});
            var two=workers.submit(()->{start.await();return store(dataSource(),b).save(request(id,"second"));});
            start.countDown();String v1=one.get(10,TimeUnit.SECONDS),v2=two.get(10,TimeUnit.SECONDS);
            assertNotEquals(v1,v2);assertEquals(Set.of(v1,v2),Set.copyOf(a.versions(id)));
            assertEquals("first",text(source(id,v1,b),"files/nested/hello.ftl"));
            assertEquals("second",text(source(id,v2,a),"files/nested/hello.ftl"));
            var broken=authority(dataSource(),()->{throw new IllegalStateException("fixture registry failure");});
            assertThrows(IllegalStateException.class,()->store(dataSource(),broken).save(request(id,"not committed")));
            assertEquals(Set.of(v1,v2),Set.copyOf(b.versions(id)));
        }
    }
    @Test void commonSettingsDurableAndValidated() throws Exception {
        String key=id();var a=authority(dataSource(),()->{});var b=authority(dataSource(),()->{});
        String first="stencil: {dataDomain: [{id: flag, type: text, value: first}]}";
        String second="stencil: {dataDomain: [{id: flag, type: text, value: second}]}";
        store(dataSource(),a).saveCommon(key,first);assertEquals(first,b.common(key).orElseThrow());
        store(dataSource(),b).saveCommon(key,second);assertEquals(second,a.common(key).orElseThrow());
        assertThrows(IllegalArgumentException.class,()->store(dataSource(),a).saveCommon(key,"stencil: {}"));
        assertEquals(second,b.common(key).orElseThrow());
    }
    @Test void invalidAssetsNeverPublishAndRowsAreImmutable() throws Exception {
        String id=id();var a=authority(dataSource(),()->{});var req=request(id,"hello");
        req.getFiles().get(1).setPath("../bad.ftl");
        assertThrows(IllegalArgumentException.class,()->store(dataSource(),a).save(req));assertTrue(a.versions(id).isEmpty());
        String serial=store(dataSource(),a).save(request(id,"ok"));
        var db=new JdbcTemplate(dataSource());
        assertThrows(org.springframework.dao.DataAccessException.class,()->db.update("update mste_editor_revision set settings='changed' where stencil_id=? and serial=?",id,serial));
        assertEquals("ok",text(source(id,serial,a),"files/nested/hello.ftl"));
    }
    @Test void firstSaveAndReloadSerializeInBothOrdersIncludingCategoryCollision() throws Exception {
        var ds=dataSource();var db=new JdbcTemplate(ds);
        for (boolean editorFirst : List.of(true,false)) for (String kind : List.of("1","0")) {
            String id=id();
            var inWrite=new CountDownLatch(1);
            var allowCommit=new CountDownLatch(1);
            var competingStarted=new CountDownLatch(1);
            Runnable block=()->{
                inWrite.countDown();
                try {if (!allowCommit.await(10,TimeUnit.SECONDS)) throw new IllegalStateException("fixture latch timeout");}
                catch (InterruptedException e) {Thread.currentThread().interrupt();throw new IllegalStateException(e);}
            };
            var editor=authority(ds,editorFirst?block:()->{});
            var reload=authority(dataSource(),editorFirst?()->{}:block);
            var entry=new MsteStencil();entry.setStencilCd(kind.equals("0")?id.substring(1):id); // canonical category alias
            entry.setStencilName("lower layer");entry.setItemKind(kind);entry.setSort(0);
            var service=new ReloadStencilMasterServiceImp();
            ReflectionTestUtils.setField(service,"durable",reload);
            ReflectionTestUtils.setField(service,"stencilRepository",registry(db,editorFirst?()->{}:block));
            Callable<String> save=()->store(ds,editor).save(request(id,"first durable source"));
            Callable<String> lower=()->{
                ReflectionTestUtils.invokeMethod(service,"saveStencilSafely",entry);
                return "reload completed";
            };
            try(var workers=Executors.newVirtualThreadPerTaskExecutor()) {
                var first=workers.submit(editorFirst?save:lower);
                assertTrue(inWrite.await(10,TimeUnit.SECONDS));
                var competing=workers.submit(()->{competingStarted.countDown();return (editorFirst?lower:save).call();});
                assertTrue(competingStarted.await(5,TimeUnit.SECONDS));
                try {assertThrows(TimeoutException.class,()->competing.get(200,TimeUnit.MILLISECONDS));}
                finally {allowCommit.countDown();}
                first.get(10,TimeUnit.SECONDS);competing.get(10,TimeUnit.SECONDS);
            } finally {allowCommit.countDown();}
            assertEquals("Durable",db.queryForObject("select name from fixture_registry where id=?",String.class,id));
            assertEquals(1,editor.versions(id).size());
            assertEquals("first durable source",text(source(id,editor.versions(id).getFirst(),reload),"files/nested/hello.ftl"));
        }
    }

    @Test void databaseReloadDoesNotHoldAnOuterPoolConnection() throws Exception {
        // One connection is sufficient for one reload, even though the authority establishes
        // its own REQUIRES_NEW transaction. The production pool has a bounded small size.
        var config=new com.zaxxer.hikari.HikariConfig();
        config.setJdbcUrl(dataSource().getUrl());config.setUsername("postgres");
        config.setPassword(System.getenv("MIREL_EDITOR_TEST_PASSWORD"));
        config.setMaximumPoolSize(1);config.setMinimumIdle(0);config.setConnectionTimeout(500);
        try(var pool=new com.zaxxer.hikari.HikariDataSource(config)) {
            var txManager=new DataSourceTransactionManager(pool);
            var db=new JdbcTemplate(pool);
            var registry=registry(db,()->{});
            var authority=new JdbcStencilRevisionAuthority(db,txManager,registry,2097152);
            String id=id();
            var service=new ReloadStencilMasterServiceImp() {
                @Override protected void read() {
                    var entry=new MsteStencil();entry.setStencilCd(id);
                    entry.setStencilName("lower layer");entry.setItemKind("1");entry.setSort(0);
                    ReflectionTestUtils.invokeMethod(this,"saveStencilSafely",entry);
                }
            };
            ReflectionTestUtils.setField(service,"durable",authority);
            if (org.springframework.util.ReflectionUtils.findField(ReloadStencilMasterServiceImp.class,"localTx")!=null)
                ReflectionTestUtils.setField(service,"localTx",new TransactionTemplate(txManager));
            var attributes=new org.springframework.transaction.annotation.AnnotationTransactionAttributeSource();
            var interceptor=new org.springframework.transaction.interceptor.TransactionInterceptor(txManager,attributes);
            var factory=new org.springframework.aop.framework.ProxyFactory(service);
            factory.setProxyTargetClass(true);factory.addAdvice(interceptor);
            var proxied=(ReloadStencilMasterService)factory.getProxy();
            assertNotNull(proxied.invoke(null).getData());
            assertEquals("lower layer",db.queryForObject("select name from fixture_registry where id=?",String.class,id));
            var local=new ReloadStencilMasterServiceImp() {
                @Override protected void read() {
                    assertTrue(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive());
                }
            };
            if (org.springframework.util.ReflectionUtils.findField(ReloadStencilMasterServiceImp.class,"localTx")!=null)
                ReflectionTestUtils.setField(local,"localTx",new TransactionTemplate(txManager));
            var localFactory=new org.springframework.aop.framework.ProxyFactory(local);
            localFactory.setProxyTargetClass(true);localFactory.addAdvice(interceptor);
            assertNotNull(((ReloadStencilMasterService)localFactory.getProxy()).invoke(null).getData());
        }
    }

    @Test void actualJpaRepositoryAndJdbcRevisionShareTransaction() throws Exception {
        var ds=dataSource();var db=new JdbcTemplate(ds);
        var factory=new org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(ds);
        factory.setManagedTypes(org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes.of(MsteStencil.class.getName()));
        factory.setJpaVendorAdapter(new org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto","validate",
                "hibernate.physical_naming_strategy","org.hibernate.boot.model.naming.PhysicalNamingStrategySnakeCaseImpl"));
        factory.afterPropertiesSet();
        try {
            var emf=Objects.requireNonNull(factory.getObject());
            var manager=new org.springframework.orm.jpa.JpaTransactionManager(emf);
            manager.setDataSource(ds);manager.afterPropertiesSet();
            var em=org.springframework.orm.jpa.SharedEntityManagerCreator.createSharedEntityManager(emf);
            var registry=new org.springframework.data.jpa.repository.support.JpaRepositoryFactory(em).getRepository(MsteStencilRepository.class);
            var authority=new JdbcStencilRevisionAuthority(db,manager,registry,2097152);
            var store=new StencilRevisionStore(registry,new TransactionTemplate(manager));
            ReflectionTestUtils.setField(store,"durable",authority);
            String good=id();
            String serial=store.save(request(good,"actual JPA"));
            assertEquals("Durable",registry.findById(good).orElseThrow().getStencilName());
            assertEquals("actual JPA",text(source(good,serial,authority),"files/nested/hello.ftl"));
            String rejected=id();
            var bad=request(rejected,"must rollback");
            bad.getFiles().getFirst().setContent(bad.getFiles().getFirst().getContent().replace("name: Durable","name: RejectFixture"));
            assertThrows(RuntimeException.class,()->store.save(bad)); // actual registry CHECK constraint
            assertTrue(authority.versions(rejected).isEmpty());
            assertTrue(registry.findById(rejected).isEmpty());
        } finally {factory.destroy();}
    }

    @Test void committedRevisionSurvivesAbruptJvmExitAndUncommittedWriteDoesNot() throws Exception {
        String committed=id(), aborted=id();
        String output=child("write",committed,"",0);
        String serial=output.lines().filter(line->line.startsWith("COMMIT_OK="))
                .map(line->line.substring("COMMIT_OK=".length())).findFirst().orElseThrow();
        assertTrue(child("read",committed,serial,0).contains("READ_OK"));
        child("abort",aborted,"",42);
        var fresh=authority(dataSource(),()->{});
        assertTrue(fresh.versions(aborted).isEmpty());
        assertFalse(Boolean.TRUE.equals(new JdbcTemplate(dataSource()).queryForObject(
                "select exists(select 1 from fixture_registry where id=?)",Boolean.class,aborted)));
        String next=store(dataSource(),fresh).save(request(aborted,"recovered"));
        assertEquals("recovered",text(source(aborted,next,fresh),"files/nested/hello.ftl"));
    }

    private String child(String mode,String id,String serial,int exit) throws Exception {
        String classpath=System.getProperty("java.class.path");
        for (ClassLoader loader=Thread.currentThread().getContextClassLoader();loader!=null;loader=loader.getParent()) {
            if (loader instanceof java.net.URLClassLoader urls) for (var url:urls.getURLs())
                if ("file".equals(url.getProtocol())) classpath+=java.io.File.pathSeparator+Path.of(url.toURI());
        }
        var output=temp.resolve(mode+".log");
        var process=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","java").toString(),
                "-cp",classpath,getClass().getName(),mode,id,serial)
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        if (!process.waitFor(30,TimeUnit.SECONDS)) {
            process.destroyForcibly();process.waitFor(5,TimeUnit.SECONDS);
            fail("Disposable JVM timed out: "+mode);
        }
        String log=java.nio.file.Files.readString(output);
        assertEquals(exit,process.exitValue(),log);
        return log;
    }

    /** Child process deliberately terminates only itself, before/after a real PostgreSQL commit. */
    public static void main(String[] args) throws Exception {
        if (!"disposable".equals(System.getenv("MIREL_EDITOR_TEST_DATABASE")))
            throw new IllegalStateException("Disposable fixture only");
        var ds=dataSource();
        String mode=args[0],id=args[1];
        var authority=authority(ds,()-> {
            if ("abort".equals(mode)) Runtime.getRuntime().halt(42);
        });
        if ("write".equals(mode)||"abort".equals(mode)) {
            String serial=store(ds,authority).save(request(id,"persisted across JVM"));
            System.out.println("COMMIT_OK="+serial);System.out.flush();
            Runtime.getRuntime().halt(0);
        } else if ("read".equals(mode)) {
            assertEquals("persisted across JVM",text(source(id,args[2],authority),"files/nested/hello.ftl"));
            System.out.println("READ_OK");
        } else throw new IllegalArgumentException("Unexpected fixture mode");
    }

}
