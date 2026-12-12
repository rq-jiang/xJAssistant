package com.acme.support.knowledge.storage;

import java.io.IOException;
import java.io.InputStream;

/** Stores original knowledge files independently of the chosen storage provider. */
public interface DocumentObjectStore {
    void put(String objectKey, InputStream content) throws IOException;
    InputStream get(String objectKey) throws IOException;
    boolean exists(String objectKey) throws IOException;
    void delete(String objectKey) throws IOException;
}
