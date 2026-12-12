package com.mtx.dataplatform.dataservice.queryexecution.reader;

/**
 * 绑定到一个已声明存储引擎与 Storage Profile 的 Reader。
 * 路由身份只有引擎和 Profile，不包含 locator，也不根据 Deadline 选择连接。
 * 读取前的预算检查由 {@link PhysicalReader#read} 约定。
 */
public interface RoutedPhysicalReader extends PhysicalReader {

    String storageEngine();

    String storageProfileId();
}
