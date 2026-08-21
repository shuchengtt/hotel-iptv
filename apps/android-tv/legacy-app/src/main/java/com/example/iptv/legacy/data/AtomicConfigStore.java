package com.example.iptv.legacy.data;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;

public final class AtomicConfigStore implements ConfigStore {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private final File publishedFile;
    private final File temporaryFile;
    private final File backupFile;
    private final MoveStrategy moveStrategy;

    public AtomicConfigStore(File folder) {
        this(folder, new RenameMoveStrategy());
    }

    AtomicConfigStore(File folder, MoveStrategy moveStrategy) {
        this.publishedFile = new File(folder, "published-config.json");
        this.temporaryFile = new File(folder, "published-config.tmp");
        this.backupFile = new File(folder, "published-config.bak");
        this.moveStrategy = moveStrategy;
    }

    @Override
    public synchronized String read() throws IOException {
        restoreInterruptedReplacement();
        if (!publishedFile.isFile()) {
            return null;
        }
        FileInputStream input = new FileInputStream(publishedFile);
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
            }
            return new String(output.toByteArray(), UTF8);
        } finally {
            input.close();
        }
    }

    @Override
    public synchronized void replace(String json) throws IOException {
        if (json == null) {
            throw new IllegalArgumentException("配置内容不能为空");
        }
        File folder = publishedFile.getParentFile();
        if (!folder.isDirectory() && !folder.mkdirs() && !folder.isDirectory()) {
            throw new IOException("无法创建配置缓存目录");
        }
        restoreInterruptedReplacement();
        deleteOrThrow(temporaryFile);
        writeAndSync(temporaryFile, json);

        boolean oldMoved = false;
        try {
            deleteOrThrow(backupFile);
            if (publishedFile.exists()) {
                if (!moveStrategy.move(publishedFile, backupFile)) {
                    throw new IOException("无法备份旧配置");
                }
                oldMoved = true;
            }
            if (!moveStrategy.move(temporaryFile, publishedFile)) {
                throw new IOException("无法替换发布配置");
            }
            deleteOrThrow(backupFile);
        } catch (IOException error) {
            if (oldMoved && !publishedFile.exists() && backupFile.exists()
                    && !moveStrategy.move(backupFile, publishedFile)) {
                throw new IOException("配置替换失败且无法恢复旧配置", error);
            }
            throw error;
        } finally {
            if (temporaryFile.exists()) {
                temporaryFile.delete();
            }
        }
    }

    @Override
    public synchronized void clear() throws IOException {
        deleteOrThrow(temporaryFile);
        deleteOrThrow(backupFile);
        deleteOrThrow(publishedFile);
    }

    private void restoreInterruptedReplacement() throws IOException {
        if (!publishedFile.exists() && backupFile.exists()
                && !moveStrategy.move(backupFile, publishedFile)) {
            throw new IOException("无法恢复上一次发布配置");
        }
    }

    private static void writeAndSync(File file, String value) throws IOException {
        FileOutputStream output = new FileOutputStream(file, false);
        try {
            output.write(value.getBytes(UTF8));
            output.flush();
            output.getFD().sync();
        } finally {
            output.close();
        }
    }

    private static void deleteOrThrow(File file) throws IOException {
        if (file.exists() && !file.delete()) {
            throw new IOException("无法清理配置缓存文件 " + file.getName());
        }
    }

    interface MoveStrategy {
        boolean move(File source, File destination);
    }

    private static final class RenameMoveStrategy implements MoveStrategy {
        @Override
        public boolean move(File source, File destination) {
            return source.renameTo(destination);
        }
    }
}
