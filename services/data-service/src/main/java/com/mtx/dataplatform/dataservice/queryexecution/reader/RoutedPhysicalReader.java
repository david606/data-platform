package com.mtx.dataplatform.dataservice.queryexecution.reader;

/** A PhysicalReader bound to one explicitly configured storage engine/profile pair. */
public interface RoutedPhysicalReader extends PhysicalReader {
    String storageEngine();
    String storageProfileId();
}
