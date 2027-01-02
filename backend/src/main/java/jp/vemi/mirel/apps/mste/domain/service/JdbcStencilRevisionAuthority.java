package jp.vemi.mirel.apps.mste.domain.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;
import jp.vemi.framework.config.StorageConfig;
import jp.vemi.mirel.apps.mste.domain.dao.entity.MsteStencil;
import jp.vemi.mirel.apps.mste.domain.dao.repository.MsteStencilRepository;
import jp.vemi.ste.domain.engine.DurableStencilLayer;
import jp.vemi.ste.domain.engine.StencilSource;
import jp.vemi.ste.domain.dto.yml.StencilSettingsReader;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.DependsOn;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Legacy Web user layer only. MCP drafts/publications retain their separate authorization and storage. */
@Component
@DependsOn("storageConfig")
@ConditionalOnProperty(name="mirel.promarker.revision-backend", havingValue="database")
public class JdbcStencilRevisionAuthority implements DurableStencilLayer {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<Map<String,String>> FILES = new TypeReference<>() {};
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final TransactionTemplate reloadTx;
    private final MsteStencilRepository registry;
    private final int maxBytes;

    public JdbcStencilRevisionAuthority(JdbcTemplate db, PlatformTransactionManager manager,
            MsteStencilRepository registry, @Value("${mirel.promarker.revision-max-bytes:2097152}") int maxBytes) {
        if (maxBytes < 1 || maxBytes > 16 * 1024 * 1024) throw new IllegalArgumentException("Invalid revision byte limit");
        this.db = db;
        this.tx = new TransactionTemplate(manager);
        // Reload is invoked from an outer service transaction. Use a real per-entry transaction,
        // not a self-invoked @Transactional method, to release each lock after its write.
        this.reloadTx = new TransactionTemplate(manager);
        this.reloadTx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.reloadTx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.registry = registry;
        this.maxBytes = maxBytes;
    }

    @PostConstruct void checkReady() throws IOException {
        // Activation is fail closed. Never create tables automatically or hide old user files.
        db.execute("select source_files from mste_editor_revision where false");
        db.execute("select body from mste_editor_common_revision where false");
        db.execute("select lock_key from mste_editor_revision_lock where false");
        Path legacy = Path.of(StorageConfig.getUserStencilDir());
        if (Files.exists(legacy)) {
            try (var paths = Files.walk(legacy)) {
                if (paths.anyMatch(p -> !p.equals(legacy) && !Files.isDirectory(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)))
                    throw new IllegalStateException("Legacy user stencil assets require explicit verified migration before database activation");
            }
        }
    }

    private void lock(String key) {
        db.update("insert into mste_editor_revision_lock(lock_key) values (?) on conflict do nothing", key);
        db.queryForObject("select lock_key from mste_editor_revision_lock where lock_key=? for update", String.class, key);
    }
    private static String hash(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private byte[] encode(Map<String,String> files) {
        try {
            byte[] bytes = JSON.writeValueAsBytes(new TreeMap<>(files));
            if (bytes.length > maxBytes) throw new IllegalArgumentException("ステンシル版の保存容量上限を超えています");
            return bytes;
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalArgumentException("Invalid revision", e); }
    }
    private static Map<String,String> decode(byte[] bytes, String expected) {
        if (!hash(bytes).equals(expected)) throw new IllegalStateException("Stored stencil revision checksum mismatch");
        try { return JSON.readValue(bytes, FILES); }
        catch (IOException e) { throw new IllegalStateException("Stored stencil revision invalid", e); }
    }

    @Override public List<String> versions(String id) {
        return db.queryForList("select serial from mste_editor_revision where stencil_id=? order by serial desc",
                String.class, StencilSource.canonical(id));
    }
    @Override public Optional<Revision> find(String id, String serial) {
        return db.query("select stencil_id, serial, created_at, source_files, source_sha256 from mste_editor_revision "
                        + "where stencil_id=? and serial=?", (rs,n) -> new Revision(rs.getString(1), rs.getString(2),
                        rs.getTimestamp(3).toInstant(), decode(rs.getBytes(4),rs.getString(5))),
                StencilSource.canonical(id), serial).stream().findFirst();
    }
    @Override public List<CatalogRevision> catalog() {
        return db.query("select stencil_id,serial,settings from mste_editor_revision order by stencil_id,serial desc",
                (rs,n) -> new CatalogRevision(rs.getString(1),rs.getString(2),rs.getString(3)));
    }
    @Override public Optional<String> common(String categoryId) {
        return db.queryForList("select body from mste_editor_common_revision where category_id=? order by revision desc limit 1",
                String.class, StencilSource.canonical(categoryId)).stream().findFirst();
    }

    public String save(String id, boolean createOnly, Function<String, Map<String,String>> prepare) {
        final String key = StencilSource.canonical(id);
        return java.util.Objects.requireNonNull(tx.execute(status -> {
            lock("revision:" + key);
            String date = db.queryForObject("select current_date", LocalDate.class).format(DateTimeFormatter.ofPattern("yyMMdd"));
            List<String> versions;
            try { versions = StencilSource.versions(key, new PathMatchingResourcePatternResolver(), this); }
            catch (IOException e) { throw new java.io.UncheckedIOException(e); }
            if (createOnly && (!versions.isEmpty() || registry.existsById(key)))
                throw new IllegalArgumentException("同じIDのステンシルが既に存在します");
            String serial = StencilRevisionStore.nextSerial(date, versions);
            Map<String,String> files = prepare.apply(serial);
            String settings = files.get(StencilSource.SETTINGS);
            byte[] bytes = encode(files);
            db.update("insert into mste_editor_revision(stencil_id,serial,settings,source_files,source_sha256) values (?,?,?,?,?)",
                    key,serial,settings,bytes,hash(bytes));
            // The compatibility registry and immutable source commit in the same transaction.
            MsteStencil entry = new MsteStencil();
            entry.setStencilCd(key);
            entry.setStencilName(StencilSettingsReader.read(settings).getStencil().getConfig().getName());
            entry.setItemKind("1"); entry.setSort(0);
            registry.saveAndFlush(entry);
            return serial;
        }));
    }
    /** Registry metadata of a lower layer/category may never replace a durable user revision. */
    boolean saveLowerLayerRegistry(MsteStencil entry) {
        final String key=StencilSource.canonical(entry.getStencilCd());
        return Boolean.TRUE.equals(reloadTx.execute(status -> {
            lock("revision:" + key);
            if (Boolean.TRUE.equals(db.queryForObject(
                    "select exists(select 1 from mste_editor_revision where stencil_id=?)",Boolean.class,key)))
                return false;
            entry.setStencilCd(key);
            registry.saveAndFlush(entry);
            return true;
        }));
    }

    public void saveCommon(String categoryId, String body) {
        String key = StencilSource.canonical(categoryId);
        if (body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > maxBytes)
            throw new IllegalArgumentException("共通設定の保存容量上限を超えています");
        tx.executeWithoutResult(status -> {
            lock("common:" + key);
            db.update("insert into mste_editor_common_revision(category_id, revision, body) "
                    + "select ?, coalesce(max(revision),0)+1, ? from mste_editor_common_revision where category_id=?",
                    key,body,key);
        });
    }
}
