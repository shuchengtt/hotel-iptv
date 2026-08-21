package com.example.iptv.legacy.data;

import java.io.IOException;

public interface ConfigStore {
    String read() throws IOException;
    void replace(String json) throws IOException;
    void clear() throws IOException;
}
