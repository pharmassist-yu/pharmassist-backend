package com.pharmassist.backend.profile;

import java.security.GeneralSecurityException;

/**
 * Port for a profile-only KEK. Implementations must authenticate wrapped keys, encode the
 * KEK version in the opaque result, and restrict unwrap to their own allowed key versions.
 * No retention or logging of input buffers. Unwrap transfers a fresh array to the caller.
 * There is intentionally no default provider, development key or plaintext mode.
 */
public interface ProfileKeyProvider {
	byte[] wrap(byte[] dataKey) throws GeneralSecurityException;

	byte[] unwrap(byte[] wrappedKey) throws GeneralSecurityException;
}
