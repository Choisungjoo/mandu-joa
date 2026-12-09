package com.example.mandujoa.persistence.integration;

import com.example.mandujoa.persistence.BaseEntity;
import com.example.mandujoa.persistence.organization.Organization;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.lang.Nullable;

/** An external business location (Google) or page (Facebook) reachable through a connected account. */
@Entity
@Table(name = "business_locations")
public class BusinessLocation extends BaseEntity {

    public enum Type { LOCATION, PAGE }

    public enum Status { ACTIVE, ARCHIVED, REMOVED_AT_PROVIDER }

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "organization_id", nullable = false)
    private Organization organization;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "connected_account_id", nullable = false)
    private ConnectedAccount connectedAccount;

    @Column(name = "provider_code", nullable = false, length = 50)
    private String providerCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "location_type", nullable = false, length = 20)
    private Type locationType = Type.LOCATION;

    @Column(name = "external_location_id", nullable = false)
    private String externalLocationId;

    @Column(name = "external_resource_name", length = 512)
    private String externalResourceName;

    @Column(name = "external_place_id")
    private String externalPlaceId;

    private String name;

    @Column(columnDefinition = "text")
    private String address;

    @Column(length = 50)
    private String phone;

    @Column(name = "website_url", length = 2048)
    private String websiteUrl;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "raw_payload", columnDefinition = "jsonb")
    private String rawPayload;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private Status status = Status.ACTIVE;

    @Column(name = "provider_data_fetched_at")
    private Instant providerDataFetchedAt;

    @Column(name = "content_purged_at")
    private Instant contentPurgedAt;

    /** Google allows review calls only with Voice of Merchant; other providers report true (V8, ADR 0006). */
    @Column(name = "has_voice_of_merchant", nullable = false)
    private boolean voiceOfMerchant = true;

    /** Why reviews are unavailable when {@link #isVoiceOfMerchant()} is false, e.g. {@code verify}. */
    @Column(name = "voice_of_merchant_reason", length = 100)
    private String voiceOfMerchantReason;

    // ADR 0008 (V10): the provider's figures for the whole location. Written and purged only by SQL
    // (SyncStore, RetentionService), so a JPA save never writes back an older value.
    @Column(name = "average_rating", precision = 3, scale = 2, insertable = false, updatable = false)
    private BigDecimal averageRating;

    @Column(name = "total_review_count", insertable = false, updatable = false)
    private Integer totalReviewCount;

    @Column(name = "review_summary_fetched_at", insertable = false, updatable = false)
    private Instant reviewSummaryFetchedAt;

    protected BusinessLocation() {}

    public BusinessLocation(Organization organization, ConnectedAccount connectedAccount, String externalLocationId) {
        this.organization = organization;
        this.connectedAccount = connectedAccount;
        this.providerCode = connectedAccount.getProviderCode();
        this.externalLocationId = externalLocationId;
    }

    public Organization getOrganization() { return organization; }
    public ConnectedAccount getConnectedAccount() { return connectedAccount; }
    public void setConnectedAccount(ConnectedAccount connectedAccount) { this.connectedAccount = connectedAccount; }
    public String getProviderCode() { return providerCode; }
    public Type getLocationType() { return locationType; }
    public void setLocationType(Type locationType) { this.locationType = locationType; }
    public String getExternalLocationId() { return externalLocationId; }
    public @Nullable String getExternalResourceName() { return externalResourceName; }
    public void setExternalResourceName(String name) { this.externalResourceName = name; }
    public @Nullable String getExternalPlaceId() { return externalPlaceId; }
    public void setExternalPlaceId(String externalPlaceId) { this.externalPlaceId = externalPlaceId; }
    public @Nullable String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public @Nullable String getAddress() { return address; }
    public void setAddress(String address) { this.address = address; }
    public @Nullable String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }
    public @Nullable String getWebsiteUrl() { return websiteUrl; }
    public void setWebsiteUrl(String websiteUrl) { this.websiteUrl = websiteUrl; }
    public @Nullable String getRawPayload() { return rawPayload; }
    public void setRawPayload(String rawPayload) { this.rawPayload = rawPayload; }
    public Status getStatus() { return status; }
    public void setStatus(Status status) { this.status = status; }
    public @Nullable Instant getProviderDataFetchedAt() { return providerDataFetchedAt; }
    public void setProviderDataFetchedAt(Instant at) { this.providerDataFetchedAt = at; }
    public @Nullable Instant getContentPurgedAt() { return contentPurgedAt; }
    public boolean isVoiceOfMerchant() { return voiceOfMerchant; }
    public void setVoiceOfMerchant(boolean voiceOfMerchant) { this.voiceOfMerchant = voiceOfMerchant; }
    public @Nullable String getVoiceOfMerchantReason() { return voiceOfMerchantReason; }
    public void setVoiceOfMerchantReason(String reason) { this.voiceOfMerchantReason = reason; }
    public @Nullable BigDecimal getAverageRating() { return averageRating; }
    public @Nullable Integer getTotalReviewCount() { return totalReviewCount; }
    public @Nullable Instant getReviewSummaryFetchedAt() { return reviewSummaryFetchedAt; }
}
