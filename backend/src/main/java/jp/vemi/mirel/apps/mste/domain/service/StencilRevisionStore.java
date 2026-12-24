package jp.vemi.mirel.apps.mste.domain.service;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.FileSystemUtils;
import org.yaml.snakeyaml.*;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.Node;
import jp.vemi.framework.config.StorageConfig;
import jp.vemi.mirel.apps.mste.domain.dao.entity.MsteStencil;
import jp.vemi.mirel.apps.mste.domain.dao.repository.MsteStencilRepository;
import jp.vemi.mirel.apps.mste.domain.dto.SaveStencilParameter;
import jp.vemi.ste.domain.dto.yml.StencilSettingsYml;
import jp.vemi.ste.domain.dto.yml.StencilSettingsReader;
import jp.vemi.ste.domain.engine.StencilSource;

/** Local editor storage. Stage outside all searchable layers, then publish by rename. */
@Component
public class StencilRevisionStore {
    private final MsteStencilRepository repository;
    private final TransactionTemplate tx;

    public StencilRevisionStore(MsteStencilRepository repository, TransactionTemplate tx) {
        this.repository = repository;
        this.tx = tx;
    }

    private static Path directory(String id) throws IOException {
        Path base = Path.of(StorageConfig.getUserStencilDir()).toAbsolutePath().normalize();
        Path target = StencilSource.safeResolve(base, StencilSource.canonical(id).substring(1)).normalize();
        if (!target.startsWith(base) || target.equals(base))
            throw new IllegalArgumentException("ステンシルIDが不正です");
        return Files.createDirectories(target);
    }

    private static LoaderOptions options() {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        return options;
    }

    private static Node field(Node parent, String key) {
        if (parent instanceof MappingNode mapping) {
            for (var pair : mapping.getValue()) {
                if (pair.getKeyNode() instanceof ScalarNode k && key.equals(k.getValue()))
                    return pair.getValueNode();
            }
        }
        return null;
    }

    private static String withRevision(String text, String id, String serial) {
        var parser = new Yaml(new SafeConstructor(options()));
        Node root = parser.compose(new java.io.StringReader(text));
        Node config = field(field(root, "stencil"), "config");
        if (!(field(config, "name") instanceof ScalarNode name) || name.getValue().isBlank())
            throw new IllegalArgumentException("stencil.config.name が必要です");
        if (!(field(config, "id") instanceof ScalarNode logicalId)
                || !id.equals(StencilSource.canonical(logicalId.getValue())) && !("/samples" + id).equals(logicalId.getValue()))
            throw new IllegalArgumentException("stencil.config.id と保存先が一致しません");
        if (!(field(config, "serial") instanceof ScalarNode revision) || revision.getAnchor() != null)
            throw new IllegalArgumentException("stencil.config.serial が必要です");
        // SnakeYAML marks count Unicode code points, not UTF-16 units. Keep comments and formatting.
        int start = text.offsetByCodePoints(0, revision.getStartMark().getIndex());
        int end = text.offsetByCodePoints(0, revision.getEndMark().getIndex());
        return text.substring(0, start) + serial + text.substring(end);
    }

    public synchronized String save(SaveStencilParameter request) throws IOException {
        String id = StencilSource.canonical(request.getStencilId());
        if (request.getFiles() == null || request.getConfig() == null)
            throw new IllegalArgumentException("config と files が必要です");
        Path dir = directory(id);
        Path work = Files.createDirectories(Path.of(StorageConfig.getUserStencilDir()).toAbsolutePath()
                .normalize().resolveSibling(".promarker-work"));
        try (var channel = FileChannel.open(work.resolve("save.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             var lock = channel.lock()) {
            String date = LocalDate.now().format(DateTimeFormatter.ofPattern("yyMMdd"));
            var versions = StencilSource.versions(id, new org.springframework.core.io.support.PathMatchingResourcePatternResolver());
            if (request.isCreateOnly() && (!versions.isEmpty() || repository.existsById(id)))
                throw new IllegalArgumentException("同じIDのステンシルが既に存在します");
            String latest = versions.stream().filter(v -> v.startsWith(date)).max(String::compareTo).orElse(date);
            // Keep lexical ordering after Z and never reuse an earlier gap.
            String serial = latest.length() == date.length() || latest.endsWith("Z")
                    ? latest + "A"
                    : latest.substring(0, latest.length()-1) + (char)(latest.charAt(latest.length()-1)+1);
            if (Files.exists(dir.resolve(serial), LinkOption.NOFOLLOW_LINKS))
                throw new IOException("版番号が既に使用されています");
            Path stage = Files.createTempDirectory(work, "draft-");
            try {
                for (var file : request.getFiles()) {
                    Path target = StencilSource.safeResolve(stage, file.getPath()).normalize();
                    if (!target.startsWith(stage) || target.equals(stage))
                        throw new IllegalArgumentException("不正な相対パスです");
                    String text = file.getContent();
                    if (text == null || text.indexOf(0) >= 0)
                        throw new IllegalArgumentException("UTF-8 テキストのみ保存できます");
                    if (file.getPath().equals(StencilSource.SETTINGS)) text = withRevision(text, id, serial);
                    if (file.getPath().endsWith(".ftl")) {
                        jp.vemi.ste.domain.engine.StencilTemplateSecurity.validate(text);
                    }
                    Files.createDirectories(target.getParent());
                    Files.writeString(target, text, StandardOpenOption.CREATE_NEW);
                }
                boolean nested = request.getFiles().stream().anyMatch(f -> f.getPath().startsWith("files/"));
                if (request.getFiles().stream().noneMatch(f -> f.getPath().endsWith(".ftl")
                        && (!nested || f.getPath().startsWith("files/"))))
                    throw new IllegalArgumentException("テンプレートが必要です");
                if (!Files.isRegularFile(stage.resolve(StencilSource.SETTINGS)))
                    throw new IllegalArgumentException("stencil-settings.yml が必要です");
                var settings = StencilSettingsReader.read(Files.readString(stage.resolve(StencilSource.SETTINGS)));
                var config = settings.getStencil().getConfig();
                if (!serial.equals(config.getSerial()))
                    throw new IllegalArgumentException("保存先と版の定義が一致しません");
                MsteStencil entry = new MsteStencil();
                entry.setStencilCd(id);
                entry.setStencilName(settings.getStencil().getConfig().getName());
                entry.setItemKind("1");
                entry.setSort(0);
                Path target = dir.resolve(serial);
                try {
                    tx.executeWithoutResult(status -> {
                        repository.saveAndFlush(entry);
                        try {
                            Files.move(stage, target, StandardCopyOption.ATOMIC_MOVE);
                        } catch (IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                    });
                } catch (RuntimeException e) {
                    if (!Files.exists(stage)) FileSystemUtils.deleteRecursively(target);
                    throw e;
                }
                return serial;
            } finally {
                FileSystemUtils.deleteRecursively(stage);
            }
        }
    }

    public synchronized void saveCommon(String categoryId, String text) throws IOException {
        var parsed = StencilSettingsReader.read(text);
        if (parsed == null || parsed.getStencil() == null || parsed.getStencil().getDataDomain() == null)
            throw new IllegalArgumentException("stencil.dataDomain が必要です");
        Path dir = directory(categoryId);
        Path target;
        try (var paths = Files.list(dir)) {
            target = paths.filter(p -> p.getFileName().toString().endsWith("_stencil-settings.yml"))
                    .sorted().findFirst().orElse(dir.resolve("common_stencil-settings.yml"));
        }
        Path temp = Files.createTempFile(dir, ".settings-", ".tmp");
        try {
            Files.writeString(temp, text);
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            if (!Files.readString(target).equals(text)) throw new IOException("共通設定が一致しません");
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
