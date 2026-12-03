/*
 * Copyright (c) 2026 Huawei Technologies Co., Ltd.
 * All Rights Reserved.
 *
 * SPDX-License-Identifier: Apache-2.0
 *
 *    Licensed under the Apache License, Version 2.0 (the "License"); you may
 *    not use this file except in compliance with the License. You may obtain
 *    a copy of the License at
 *
 *         http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS, WITHOUT
 *    WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the
 *    License for the specific language governing permissions and limitations
 *    under the License.
 */

package dev.openan.workflow.engine.client;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import com.fasterxml.jackson.databind.module.SimpleModule;
import java.io.IOException;
import java.util.Map;
import org.a2aproject.sdk.spec.APIKeySecurityScheme;
import org.a2aproject.sdk.spec.AgentCardSignature;
import org.a2aproject.sdk.spec.HTTPAuthSecurityScheme;
import org.a2aproject.sdk.spec.MutualTLSSecurityScheme;
import org.a2aproject.sdk.spec.OAuth2SecurityScheme;
import org.a2aproject.sdk.spec.OpenIdConnectSecurityScheme;
import org.a2aproject.sdk.spec.SecurityScheme;

/**
 * Jackson module that teaches Jackson how to deserialize the {@link SecurityScheme} interface by
 * inspecting the oneOf key (e.g. "httpAuthSecurityScheme", "apiKeySecurityScheme").
 *
 * <p>The A2A-T AgentCard JSON uses a discriminated oneOf structure for security schemes: each
 * scheme object has exactly one key that identifies the concrete type. This module maps those keys
 * to the SDK's concrete SecurityScheme record implementations.
 *
 * <p>Required fields (validated before passing to SDK constructors):
 *
 * <ul>
 *   <li>httpAuthSecurityScheme: scheme (must not be null)
 *   <li>apiKeySecurityScheme: name (must not be null)
 *   <li>openIdConnectSecurityScheme: openIdConnectUrl (must not be null)
 * </ul>
 *
 * Optional fields (bearerFormat, description, oauth2MetadataUrl) accept null.
 */
public final class AgentCardJacksonModule extends SimpleModule {

  public AgentCardJacksonModule() {
    addDeserializer(SecurityScheme.class, new SecuritySchemeDeserializer());
    addDeserializer(
        org.a2aproject.sdk.spec.SecurityRequirement.class, new SecurityRequirementDeserializer());
    setMixInAnnotation(AgentCardSignature.class, AgentCardSignatureMixin.class);
  }

  // The A2A wire field is "protected"; the Java record accessor uses "protectedHeader".
  private abstract static class AgentCardSignatureMixin {
    @JsonCreator
    AgentCardSignatureMixin(
        @JsonProperty("header") Map<String, Object> header,
        @JsonProperty("protected") @JsonAlias("protectedHeader") String protectedHeader,
        @JsonProperty("signature") String signature) {}

    @JsonProperty("protected")
    abstract String protectedHeader();
  }

  /** Deserializes one-of security schemes, accepting both structured and OpenAPI-style shapes. */
  public static final class SecuritySchemeDeserializer extends StdDeserializer<SecurityScheme> {

    private static final Map<String, String> TYPE_KEYS =
        Map.of(
            "httpAuthSecurityScheme", "httpAuthSecurityScheme",
            "apiKeySecurityScheme", "apiKeySecurityScheme",
            "oauth2SecurityScheme", "oauth2SecurityScheme",
            "openIdConnectSecurityScheme", "openIdConnectSecurityScheme",
            "mtlsSecurityScheme", "mtlsSecurityScheme");

    public SecuritySchemeDeserializer() {
      super(SecurityScheme.class);
    }

    private static String textOrNull(JsonNode node, String field) {
      return node.has(field) ? node.get(field).asText() : null;
    }

    @Override
    public SecurityScheme deserialize(JsonParser p, DeserializationContext ctxt)
        throws IOException {
      JsonNode node = p.getCodec().readTree(p);
      for (var entry : TYPE_KEYS.entrySet()) {
        if (node.has(entry.getKey())) {
          JsonNode inner = node.get(entry.getKey());
          return switch (entry.getKey()) {
            case "httpAuthSecurityScheme" -> {
              String scheme = textOrNull(inner, "scheme");
              if (scheme == null) {
                throw ctxt.instantiationException(
                    HTTPAuthSecurityScheme.class,
                    "httpAuthSecurityScheme: 'scheme' field is required");
              }
              yield new HTTPAuthSecurityScheme(
                  textOrNull(inner, "bearerFormat"), scheme, textOrNull(inner, "description"));
            }
            case "apiKeySecurityScheme" -> {
              String name = textOrNull(inner, "name");
              if (name == null) {
                throw ctxt.instantiationException(
                    APIKeySecurityScheme.class, "apiKeySecurityScheme: 'name' field is required");
              }
              String location = textOrNull(inner, "location");
              if (location == null) location = textOrNull(inner, "in");
              if (location == null) {
                throw ctxt.instantiationException(
                    APIKeySecurityScheme.class,
                    "apiKeySecurityScheme: 'location' field is required");
              }
              yield new APIKeySecurityScheme(
                  APIKeySecurityScheme.Location.fromString(location),
                  name,
                  textOrNull(inner, "description"));
            }
            case "mtlsSecurityScheme" ->
                new MutualTLSSecurityScheme(textOrNull(inner, "description"));
            case "oauth2SecurityScheme" ->
                new OAuth2SecurityScheme(
                    null, textOrNull(inner, "description"), textOrNull(inner, "oauth2MetadataUrl"));
            case "openIdConnectSecurityScheme" -> {
              String url = textOrNull(inner, "openIdConnectUrl");
              if (url == null) {
                throw ctxt.instantiationException(
                    OpenIdConnectSecurityScheme.class,
                    "openIdConnectSecurityScheme: 'openIdConnectUrl' field is required");
              }
              yield new OpenIdConnectSecurityScheme(url, textOrNull(inner, "description"));
            }
            default -> null;
          };
        }
      }
      return null;
    }
  }

  /**
   * Deserializes SecurityRequirement from JSON like: {"schemes": {"bearerAuth": {}}} The SDK type
   * is {@code Map<String, List<String>>}, so empty objects become empty lists.
   */
  public static final class SecurityRequirementDeserializer
      extends StdDeserializer<org.a2aproject.sdk.spec.SecurityRequirement> {

    public SecurityRequirementDeserializer() {
      super(org.a2aproject.sdk.spec.SecurityRequirement.class);
    }

    @Override
    public org.a2aproject.sdk.spec.SecurityRequirement deserialize(
        JsonParser p, DeserializationContext ctxt) throws IOException {
      JsonNode node = p.getCodec().readTree(p);
      var schemes = new java.util.LinkedHashMap<String, java.util.List<String>>();
      if (node.has("schemes") && node.get("schemes").isObject()) {
        for (var entry : node.get("schemes").properties()) {
          JsonNode scopes = entry.getValue();
          if (scopes.isArray()) {
            var values = new java.util.ArrayList<String>();
            for (JsonNode scope : scopes) {
              if (!scope.isTextual()) {
                throw ctxt.weirdStringException(
                    scope.toString(), String.class, "security requirement scopes must be strings");
              }
              values.add(scope.asText());
            }
            schemes.put(entry.getKey(), java.util.List.copyOf(values));
          } else if (scopes.isObject() && scopes.isEmpty()) {
            schemes.put(entry.getKey(), java.util.List.of());
          } else {
            throw ctxt.weirdStringException(
                scopes.toString(),
                String.class,
                "security requirement '" + entry.getKey() + "' scopes must be an array");
          }
        }
      }
      return new org.a2aproject.sdk.spec.SecurityRequirement(schemes);
    }
  }
}
