package com.tomatolive.auth.domain;

import java.util.Locale;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

@Converter
public class UserRoleConverter implements AttributeConverter<UserRole, String> {

	@Override
	public String convertToDatabaseColumn(UserRole role) {
		return role == null ? null : role.name().toLowerCase(Locale.ROOT);
	}

	@Override
	public UserRole convertToEntityAttribute(String value) {
		return value == null ? null : UserRole.valueOf(value.toUpperCase(Locale.ROOT));
	}
}
