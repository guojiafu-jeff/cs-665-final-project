/**
 * Name: JIAFU GUO
 * Course: CS-665 Software Designs & Patterns
 * Date: 12/08/2026
 * File Name: ProviderResult.java
 * Description: What a provider hands back when a call succeeds: the output and the usage.
 */

package edu.bu.met.cs665.provider;

import edu.bu.met.cs665.core.Usage;

/**
 * The answer of a provider to one request that succeeded.
 *
 * @param output the generated text, or the location of the generated picture or video
 * @param usage what the provider reports it used. The real cost is worked out from it.
 */
public record ProviderResult(String output, Usage usage) {

    /**
     * Check the two values when a result is created.
     *
     * @throws IllegalArgumentException if a value is missing
     */
    public ProviderResult {
        if (output == null || usage == null) {
            throw new IllegalArgumentException("output and usage are required");
        }
    }

}
