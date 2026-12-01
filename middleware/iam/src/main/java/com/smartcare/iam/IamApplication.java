package com.smartcare.iam;

import jakarta.ws.rs.ApplicationPath;
import jakarta.ws.rs.core.Application;

/** IAM REST base: {@code /iam/api} (context root from jboss-web.xml). */
@ApplicationPath("/api")
public class IamApplication extends Application {
}
