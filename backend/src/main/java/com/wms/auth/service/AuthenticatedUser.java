package com.wms.auth.service;

import java.util.Set;

/**
 * Principal stored in the security context for the duration of one request.
 *
 * @param warehouseIds  warehouses from user_warehouses
 * @param allWarehouses true for ADMIN, who may operate in every warehouse
 */
public record AuthenticatedUser(Long id, String username, Set<String> permissions,
                                Set<Long> warehouseIds, boolean allWarehouses) {

    public boolean canAccessWarehouse(Long warehouseId) {
        return allWarehouses || warehouseIds.contains(warehouseId);
    }
}
