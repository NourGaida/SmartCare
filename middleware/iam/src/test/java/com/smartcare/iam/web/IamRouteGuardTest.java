package com.smartcare.iam.web;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

// No MongoDB: this guard runs on every build, locally too.
class IamRouteGuardTest {

    @Test
    void everyRouteInTheCodeIsInTheMatrixAndNothingElse() {
        Set<String> code = RouteCatalog.discover(AuthResource.class).keySet();
        Set<String> matrix = IamAuthorizationMatrix.ROUTES.keySet();
        assertEquals(List.of(), code.stream().filter(route -> !matrix.contains(route)).sorted().toList(),
                "Routes in the code but not in IamAuthorizationMatrix: add a row and its cases.");
        assertEquals(List.of(), matrix.stream().filter(route -> !code.contains(route)).sorted().toList(),
                "Rows in IamAuthorizationMatrix with no route in the code: remove or rename them.");
    }
}
