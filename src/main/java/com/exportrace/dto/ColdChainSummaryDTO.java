package com.exportrace.dto;

/**
 * Fuente única de verdad (backend) del estado de conformidad térmica de un lote (OBS-RC4-02 / Opción 2 Estricta).
 * Diferencia explícitamente:
 *  1. Lectura histórica crítica (inmutable)
 *  2. Desviación térmica activa
 *  3. Error de digitación rectificado (auditable)
 *  4. Subsanación registrada (pendiente de evaluación QA)
 *  5. Evaluación QA favorable
 *  6. Evaluación QA desfavorable
 *  7. Conformidad térmica vigente
 */
public class ColdChainSummaryDTO {
    private String lotId;
    private String lotCode;

    /**
     * Estados canónicos de conformidad térmica vigente:
     * NO_DATA | ACTIVE_DEVIATION | QA_UNFAVORABLE | PENDING_QA_EVALUATION |
     * STALE_DATA | WARNING_ACTIVE | CONFORME | CONFORME_REMEDIATED | CONFORME_RECTIFIED
     */
    private String currentComplianceState;
    private boolean compliant;
    private boolean certificationEligible;
    private boolean dispatchEligible;
    private boolean fresh;
    private String blockingReason;

    private int totalReadings;
    private Double latestTemperature;
    private String latestStatus;
    private String latestRecordedAt;
    private boolean latestRectified;

    // 1. Lectura histórica crítica (inmutable)
    private boolean hasHistoricalCriticalReading;
    private int historicalCriticalCount;

    // 2. Desviación térmica activa
    private boolean hasActiveDeviation;
    private int activeIncidentCount;
    private int unlinkedCriticalCount;

    // 3. Error de digitación rectificado
    private boolean hasRectifiedDataEntryError;
    private int rectifiedDataEntryErrorCount;

    // 4. Subsanación registrada (pendiente de evaluación QA explícita)
    private boolean hasRecordedRemediationPendingQa;
    private int remediatedPendingQaCount;

    // 5. Evaluación QA favorable
    private int qaFavorableCount;

    // 6. Evaluación QA desfavorable
    private boolean hasQaUnfavorable;
    private int qaUnfavorableCount;

    // 7. Perfil térmico del producto
    private ThermalProfileDTO thermalProfile;

    public ColdChainSummaryDTO() {}

    public String getLotId() { return lotId; }
    public void setLotId(String lotId) { this.lotId = lotId; }

    public String getLotCode() { return lotCode; }
    public void setLotCode(String lotCode) { this.lotCode = lotCode; }

    public String getCurrentComplianceState() { return currentComplianceState; }
    public void setCurrentComplianceState(String currentComplianceState) { this.currentComplianceState = currentComplianceState; }

    public boolean isCompliant() { return compliant; }
    public void setCompliant(boolean compliant) { this.compliant = compliant; }

    public boolean isCertificationEligible() { return certificationEligible; }
    public void setCertificationEligible(boolean certificationEligible) { this.certificationEligible = certificationEligible; }

    public boolean isDispatchEligible() { return dispatchEligible; }
    public void setDispatchEligible(boolean dispatchEligible) { this.dispatchEligible = dispatchEligible; }

    public boolean isFresh() { return fresh; }
    public void setFresh(boolean fresh) { this.fresh = fresh; }

    public String getBlockingReason() { return blockingReason; }
    public void setBlockingReason(String blockingReason) { this.blockingReason = blockingReason; }

    public int getTotalReadings() { return totalReadings; }
    public void setTotalReadings(int totalReadings) { this.totalReadings = totalReadings; }

    public Double getLatestTemperature() { return latestTemperature; }
    public void setLatestTemperature(Double latestTemperature) { this.latestTemperature = latestTemperature; }

    public String getLatestStatus() { return latestStatus; }
    public void setLatestStatus(String latestStatus) { this.latestStatus = latestStatus; }

    public String getLatestRecordedAt() { return latestRecordedAt; }
    public void setLatestRecordedAt(String latestRecordedAt) { this.latestRecordedAt = latestRecordedAt; }

    public boolean isLatestRectified() { return latestRectified; }
    public void setLatestRectified(boolean latestRectified) { this.latestRectified = latestRectified; }

    public boolean isHasHistoricalCriticalReading() { return hasHistoricalCriticalReading; }
    public void setHasHistoricalCriticalReading(boolean hasHistoricalCriticalReading) { this.hasHistoricalCriticalReading = hasHistoricalCriticalReading; }

    public int getHistoricalCriticalCount() { return historicalCriticalCount; }
    public void setHistoricalCriticalCount(int historicalCriticalCount) { this.historicalCriticalCount = historicalCriticalCount; }

    public boolean isHasActiveDeviation() { return hasActiveDeviation; }
    public void setHasActiveDeviation(boolean hasActiveDeviation) { this.hasActiveDeviation = hasActiveDeviation; }

    public int getActiveIncidentCount() { return activeIncidentCount; }
    public void setActiveIncidentCount(int activeIncidentCount) { this.activeIncidentCount = activeIncidentCount; }

    public int getUnlinkedCriticalCount() { return unlinkedCriticalCount; }
    public void setUnlinkedCriticalCount(int unlinkedCriticalCount) { this.unlinkedCriticalCount = unlinkedCriticalCount; }

    public boolean isHasRectifiedDataEntryError() { return hasRectifiedDataEntryError; }
    public void setHasRectifiedDataEntryError(boolean hasRectifiedDataEntryError) { this.hasRectifiedDataEntryError = hasRectifiedDataEntryError; }

    public int getRectifiedDataEntryErrorCount() { return rectifiedDataEntryErrorCount; }
    public void setRectifiedDataEntryErrorCount(int rectifiedDataEntryErrorCount) { this.rectifiedDataEntryErrorCount = rectifiedDataEntryErrorCount; }

    public boolean isHasRecordedRemediationPendingQa() { return hasRecordedRemediationPendingQa; }
    public void setHasRecordedRemediationPendingQa(boolean hasRecordedRemediationPendingQa) { this.hasRecordedRemediationPendingQa = hasRecordedRemediationPendingQa; }

    public int getRemediatedPendingQaCount() { return remediatedPendingQaCount; }
    public void setRemediatedPendingQaCount(int remediatedPendingQaCount) { this.remediatedPendingQaCount = remediatedPendingQaCount; }

    public int getQaFavorableCount() { return qaFavorableCount; }
    public void setQaFavorableCount(int qaFavorableCount) { this.qaFavorableCount = qaFavorableCount; }

    public boolean isHasQaUnfavorable() { return hasQaUnfavorable; }
    public void setHasQaUnfavorable(boolean hasQaUnfavorable) { this.hasQaUnfavorable = hasQaUnfavorable; }

    public int getQaUnfavorableCount() { return qaUnfavorableCount; }
    public void setQaUnfavorableCount(int qaUnfavorableCount) { this.qaUnfavorableCount = qaUnfavorableCount; }

    public ThermalProfileDTO getThermalProfile() { return thermalProfile; }
    public void setThermalProfile(ThermalProfileDTO thermalProfile) { this.thermalProfile = thermalProfile; }
}
