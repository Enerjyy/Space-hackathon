package com.enerjy.bankService.bank.api;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Настройки нового API банка в bankService (ADR-14).
 *
 * <p>Демо-клиент по умолчанию: в архиве бот работает от лица одного клиента;
 * слот {@code clientId} из текста переопределяет значение. Инициатор/подписант —
 * демо-константы архива.</p>
 */
@ConfigurationProperties(prefix = "bank.api")
public class BankApiProperties {

    /** Клиент по умолчанию, если пользователь не назвал id. */
    private long defaultClientId = 2000000020L;

    /** customerCreatorId при создании документа. */
    private long customerCreatorId = 30700047L;

    /** signerId при подписании. */
    private long signerId = 30700047L;

    /** serviceType создаваемого документа. */
    private String serviceType = "MOBILE_CLIENT";

    /** signType подписи (демо). */
    private String signType = "GOS_ECP";

    public long getDefaultClientId() {
        return defaultClientId;
    }

    public void setDefaultClientId(long defaultClientId) {
        this.defaultClientId = defaultClientId;
    }

    public long getCustomerCreatorId() {
        return customerCreatorId;
    }

    public void setCustomerCreatorId(long customerCreatorId) {
        this.customerCreatorId = customerCreatorId;
    }

    public long getSignerId() {
        return signerId;
    }

    public void setSignerId(long signerId) {
        this.signerId = signerId;
    }

    public String getServiceType() {
        return serviceType;
    }

    public void setServiceType(String serviceType) {
        this.serviceType = serviceType;
    }

    public String getSignType() {
        return signType;
    }

    public void setSignType(String signType) {
        this.signType = signType;
    }
}
