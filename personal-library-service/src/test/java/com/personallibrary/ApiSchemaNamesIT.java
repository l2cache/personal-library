package com.personallibrary;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * The OpenAPI document names a schema by the simple name of its class, so two records of the API with one simple name (say
 * two nested {@code Item} records) would be merged into one schema and the generated UI types would be wrong for one of
 * them. Walks the request and response types of every endpoint and fails when two different classes share a name.
 */
@AutoConfigureMockMvc
class ApiSchemaNamesIT extends AbstractIntegrationTest {

    @Autowired
    @org.springframework.beans.factory.annotation.Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mapping;

    @Test
    void noTwoTypesOfTheApiShareASchemaName() {
        Map<String, Set<Class<?>>> bySimpleName = new LinkedHashMap<>();
        Set<Type> seen = new HashSet<>();
        for (HandlerMethod handler : mapping.getHandlerMethods().values()) {
            if (!handler.getBeanType().getName().startsWith("com.personallibrary")) {
                continue;
            }
            Method method = handler.getMethod();
            collect(method.getGenericReturnType(), bySimpleName, seen);
            for (var parameter : handler.getMethodParameters()) {
                if (parameter.hasParameterAnnotation(RequestBody.class)) {
                    collect(parameter.getGenericParameterType(), bySimpleName, seen);
                }
            }
        }

        assertThat(bySimpleName).as("the API has types").isNotEmpty();
        Map<String, Set<Class<?>>> clashes = new LinkedHashMap<>();
        bySimpleName.forEach((name, classes) -> {
            if (classes.size() > 1) {
                clashes.put(name, classes);
            }
        });
        assertThat(clashes).as("schema names that two classes share").isEmpty();
    }

    /** Two classes of one simple name in the types an endpoint exposes are found by the walk. */
    @Test
    void theWalkFindsTwoClassesWithOneName() {
        record Holder(First.Item first, Second.Item second) {
        }
        Map<String, Set<Class<?>>> found = new LinkedHashMap<>();

        collect(Holder.class, found, new HashSet<>());

        assertThat(found.get("Item")).containsExactlyInAnyOrder(First.Item.class, Second.Item.class);
    }

    record First() {
        record Item(String a) {
        }
    }

    record Second() {
        record Item(String b) {
        }
    }

    private static void collect(Type type, Map<String, Set<Class<?>>> found, Set<Type> seen) {
        if (type == null || !seen.add(type)) {
            return;
        }
        if (type instanceof ParameterizedType parameterized) {
            collect(parameterized.getRawType(), found, seen);
            for (Type argument : parameterized.getActualTypeArguments()) {
                collect(argument, found, seen);
            }
        } else if (type instanceof GenericArrayType array) {
            collect(array.getGenericComponentType(), found, seen);
        } else if (type instanceof Class<?> clazz) {
            if (clazz.isArray()) {
                collect(clazz.getComponentType(), found, seen);
            } else if (clazz.isRecord() && clazz.getName().startsWith("com.personallibrary")) {
                found.computeIfAbsent(clazz.getSimpleName(), k -> new LinkedHashSet<>()).add(clazz);
                for (RecordComponent component : clazz.getRecordComponents()) {
                    collect(component.getGenericType(), found, seen);
                }
            }
        }
    }
}
