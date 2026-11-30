package eu.taxido.backend.drivers.application;

import java.time.Instant;
import java.util.UUID;
import java.math.BigDecimal;
import com.fasterxml.jackson.annotation.JsonInclude;

public record DriverView(UUID driverId, UUID accountId, String approvalStatus, boolean online,
                         Instant approvedAt, Instant createdAt, Instant updatedAt,
                         @JsonInclude(JsonInclude.Include.NON_NULL) String displayName,
                         @JsonInclude(JsonInclude.Include.NON_NULL) String profileImageReference,
                         @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal ratingAverage,
                         @JsonInclude(JsonInclude.Include.NON_NULL) Long ratingCount) {
    public DriverView(UUID driverId,UUID accountId,String approvalStatus,boolean online,Instant approvedAt,Instant createdAt,Instant updatedAt) {
        this(driverId,accountId,approvalStatus,online,approvedAt,createdAt,updatedAt,null,null,null,null);
    }
    DriverView withCustomerProfile(String name,boolean hasImage,DriverCustomerProfile.Rating rating) {
        return new DriverView(driverId,accountId,approvalStatus,online,approvedAt,createdAt,updatedAt,name,
                hasImage?"/api/v1/drivers/me/profile-image":null,rating.average(),rating.count());
    }
    DriverView withUpdatedAt(Instant value) {
        return new DriverView(driverId,accountId,approvalStatus,online,approvedAt,createdAt,value,
                displayName,profileImageReference,ratingAverage,ratingCount);
    }
    @Override public String toString(){return "DriverView[redacted]";}
}
