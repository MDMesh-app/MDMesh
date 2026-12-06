/*
 *
 * Headwind MDM: Open Source Android MDM Software
 * https://h-mdm.com
 *
 * Copyright (C) 2019 Headwind Solutions LLC (http://h-sms.com)
 * Modified by the MDMesh contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 */

package com.hmdm.persistence.mapper;

import com.hmdm.persistence.domain.DeviceSearchRequest;
import com.hmdm.rest.json.CustomerSearchRequest;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.SelectKey;
import org.apache.ibatis.annotations.Update;
import com.hmdm.persistence.domain.Customer;

import java.util.List;

/**
 * <p>An ORM mapper for {@link Customer} domain object.</p>
 *
 * @author isv
 */
public interface CustomerMapper {

    String SELECT_BASE = "SELECT customers.* FROM customers ";

    @Select({SELECT_BASE})
    List<Customer> findAll();

    @Select({SELECT_BASE + "WHERE " +
            " customerStatus='customer.new' OR " +
            " customerStatus='customer.active' OR " +
            " customerStatus='customer.inactive' OR " +
            " customerStatus='customer.pause' OR " +
            " customerStatus='customer.abandon' "
    })
    List<Customer> findFollowedUp();

    @Select({SELECT_BASE + " WHERE master = FALSE ORDER BY name"})
    List<Customer> findAllExceptMaster();

    @Insert({"INSERT INTO customers (name, email, description, filesDir, master, prefix, registrationTime, " +
             "accountType, expiryTime, deviceLimit, customerStatus, firstName, lastName, language, " +
             "inactiveState, pauseState, abandonState, sizeLimit, signupStatus, signupToken) " +
             "VALUES (#{name}, #{email}, #{description}, #{filesDir}, FALSE, #{prefix}, #{registrationTime}, " +
             "#{accountType}, #{expiryTime}, #{deviceLimit}, #{customerStatus}, #{firstName}, #{lastName}, #{language}, " + "" +
            "#{inactiveState}, #{pauseState}, #{abandonState}, #{sizeLimit}, #{signupStatus}, #{signupToken})"})
    @SelectKey( statement = "SELECT currval('customers_id_seq')", keyColumn = "id",
            keyProperty = "id", before = false, resultType = int.class )
    void insert(Customer customer);

    @Update({"UPDATE customers SET name=#{name}, email=#{email}, description=#{description}, " +
            "accountType=#{accountType}, expiryTime=#{expiryTime}, deviceLimit=#{deviceLimit}, " +
            "customerStatus=#{customerStatus}, firstName=#{firstName}, lastName=#{lastName}, language=#{language}, " +
            "inactiveState=#{inactiveState}, pauseState=#{pauseState}, abandonState=#{abandonState}, " +
            "sizeLimit=#{sizeLimit}, signupStatus=#{signupStatus}, signupToken=#{signupToken} " +
            "WHERE id=#{id} AND master = FALSE"})
    void update(Customer customer);

    @Delete({"DELETE FROM customers WHERE id=#{id} AND master = FALSE"})
    void delete(@Param("id") Integer id);

    @Select({SELECT_BASE +
            "WHERE master = FALSE " +
            "AND (LOWER(name) LIKE #{filter} OR LOWER(description) LIKE #{filter}) " +
            "ORDER BY name"})
    List<Customer> findAllByValue(@Param("filter") String value);

    @Select({SELECT_BASE + " WHERE id=#{id}"})
    Customer findCustomerById(@Param("id") Integer id);

    @Select({"SELECT customers.* " +
            "FROM customers " +
            "WHERE id = #{id}"})
    Customer findCustomerByIdForUpdate(@Param("id") Integer id);

    /** Serializes a Service Mode plan consumption with another tenant write in the same transaction. */
    @Select("SELECT id FROM customers WHERE id = #{id} FOR UPDATE")
    Integer lockServiceQuotaCustomer(@Param("id") int customerId);

    @Select({SELECT_BASE + " WHERE LOWER(name) = LOWER(#{name}) LIMIT 1"})
    Customer findCustomerByName(@Param("name") String name);

    @Select({SELECT_BASE + " WHERE LOWER(email) = LOWER(#{email}) LIMIT 1"})
    Customer findCustomerByEmail(@Param("email") String email);

    @Select("SELECT EXISTS (SELECT 1 FROM customers WHERE LOWER(prefix) = LOWER(#{prefix}))")
    boolean isPrefixUsed(@Param("prefix") String prefix);

    @Select("SELECT EXISTS (SELECT 1 FROM customers WHERE id > 1 LIMIT 1)")
    boolean isMultiTenant();

    @Update("UPDATE customers SET lastLoginTime = #{time} WHERE id = #{id}")
    int recordLastLoginTime(@Param("id") int customerId, @Param("time") long time);

    /** Shared-service state only: master customer is never a tenant lifecycle target. */
    @Update("UPDATE customers SET serviceStatus = #{status} WHERE id = #{id} AND master = FALSE AND name <> 'DEFAULT'")
    int updateServiceStatus(@Param("id") int customerId, @Param("status") String status);

    @Select("SELECT serviceStatus FROM customers WHERE id = #{id} AND master = FALSE AND name <> 'DEFAULT'")
    String findServiceStatus(@Param("id") int customerId);

    @Select("SELECT count(*) FROM devices d JOIN customers c ON c.id = d.customerId WHERE c.master OR c.name = 'DEFAULT'")
    long countPlatformDevices();

    @Update("UPDATE agentEnrollmentToken SET revokedAt = #{now} WHERE revokedAt IS NULL AND customerId IN "
            + "(SELECT id FROM customers WHERE master OR name = 'DEFAULT')")
    void revokePlatformEnrollmentTokens(@Param("now") long now);

    /** Shared-install policy belongs to the DEFAULT platform customer, never to a tenant. */
    @Select("SELECT sharedOperatingProfile FROM customers WHERE name = 'DEFAULT' LIMIT 1")
    String findSharedOperatingProfile();

    /** Non-null after a one-way promotion; this is a durable database seal, not merely a UI state. */
    @Select("SELECT sharedOperatingProfileSealedAt FROM customers WHERE name = 'DEFAULT' LIMIT 1")
    Long findSharedOperatingProfileSealedAt();

    @Update("UPDATE customers SET sharedOperatingProfile = #{profile}, sharedOperatingProfileSealedAt = " +
            "COALESCE(sharedOperatingProfileSealedAt, (EXTRACT(EPOCH FROM clock_timestamp()) * 1000)::BIGINT) " +
            "WHERE name = 'DEFAULT' AND sharedOperatingProfile = 'trusted-family' AND sharedOperatingProfileSealedAt IS NULL")
    int updateSharedOperatingProfile(@Param("profile") String profile);

    /** Plan fields are intentionally separate from the legacy customer profile update path. */
    @Update("UPDATE customers SET deviceLimit=#{deviceLimit}, sizeLimit=#{sizeLimit}, userLimit=#{userLimit}, " +
            "applicationLimit=#{applicationLimit} WHERE id=#{id} AND master = FALSE AND name <> 'DEFAULT'")
    int updateServiceLimits(Customer customer);

    List<Customer> searchCustomers(CustomerSearchRequest request);

    Long countAllCustomers(CustomerSearchRequest request);
}
