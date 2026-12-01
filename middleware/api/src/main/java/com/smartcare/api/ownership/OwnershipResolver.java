package com.smartcare.api.ownership;

import com.smartcare.api.persistence.Measurement;

public interface OwnershipResolver {

    OwnershipResolution resolve(Measurement measurement);
}
