package com.zipinfo.project.ai.model.dto;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * AI 비교에 쓰는 매물 한 줄(7-1d 설계 b판 3절). MyBatis가 {@code selectStockForAi}의 열 칸을 글로 채운다.
 * 아홉 칸은 일꾼이 받는 이름·꼴 그대로이고(일꾼의 {@code Listing.NINE} 차례), 꼴을 바꾸는 일은 일꾼이 한다.
 * {@link #toString()}은 매물 글을 내지 않는다.
 */
public class AiStockRow {
    private String stockName;
    private String stockAddress;
    private String stockForm;
    private String stockType;
    private String stockSellPrice;
    private String stockFeeMonth;
    private String exclusiveArea;
    private String currentFloor;
    private String useApprovalDate;
    private String sellYn;

    public AiStockRow() {
    }

    /** 일꾼에 보낼 아홉 칸(차례도 일꾼과 같다). NULL 칸은 null 그대로다. */
    public Map<String, String> nine() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("stockName", stockName);
        m.put("stockAddress", stockAddress);
        m.put("stockForm", stockForm);
        m.put("stockType", stockType);
        m.put("stockSellPrice", stockSellPrice);
        m.put("stockFeeMonth", stockFeeMonth);
        m.put("exclusiveArea", exclusiveArea);
        m.put("currentFloor", currentFloor);
        m.put("useApprovalDate", useApprovalDate);
        return Collections.unmodifiableMap(m);
    }

    /** 거래가 끝난 매물인가(SELL_YN이 Y). */
    public boolean sold() {
        return "Y".equals(sellYn);
    }

    @Override
    public String toString() {
        return "AiStockRow[가림]";
    }

    public String getStockName() {
        return stockName;
    }

    public void setStockName(String stockName) {
        this.stockName = stockName;
    }

    public String getStockAddress() {
        return stockAddress;
    }

    public void setStockAddress(String stockAddress) {
        this.stockAddress = stockAddress;
    }

    public String getStockForm() {
        return stockForm;
    }

    public void setStockForm(String stockForm) {
        this.stockForm = stockForm;
    }

    public String getStockType() {
        return stockType;
    }

    public void setStockType(String stockType) {
        this.stockType = stockType;
    }

    public String getStockSellPrice() {
        return stockSellPrice;
    }

    public void setStockSellPrice(String stockSellPrice) {
        this.stockSellPrice = stockSellPrice;
    }

    public String getStockFeeMonth() {
        return stockFeeMonth;
    }

    public void setStockFeeMonth(String stockFeeMonth) {
        this.stockFeeMonth = stockFeeMonth;
    }

    public String getExclusiveArea() {
        return exclusiveArea;
    }

    public void setExclusiveArea(String exclusiveArea) {
        this.exclusiveArea = exclusiveArea;
    }

    public String getCurrentFloor() {
        return currentFloor;
    }

    public void setCurrentFloor(String currentFloor) {
        this.currentFloor = currentFloor;
    }

    public String getUseApprovalDate() {
        return useApprovalDate;
    }

    public void setUseApprovalDate(String useApprovalDate) {
        this.useApprovalDate = useApprovalDate;
    }

    public String getSellYn() {
        return sellYn;
    }

    public void setSellYn(String sellYn) {
        this.sellYn = sellYn;
    }
}
