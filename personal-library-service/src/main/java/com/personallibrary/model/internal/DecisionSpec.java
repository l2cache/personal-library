package com.personallibrary.model.internal;

import java.util.List;
import java.util.Map;

/**
 * The structure of a decision file: the state template and the questions, as written (templates not yet rendered).
 *
 * @param state     the {@code ## State} template
 * @param questions in file order, by name
 */
record DecisionSpec(String state, Map<String, Question> questions) {

    enum Type {
        YES_NO("yes-no"), CHOICE("choice"), SCORE("score");

        final String key;

        Type(String key) {
            this.key = key;
        }

        static Type fromKey(String key) {
            for (Type t : values()) {
                if (t.key.equals(key)) {
                    return t;
                }
            }
            return null;
        }
    }

    /** A level of a score question, templates. */
    record Level(String label, String description) {
    }

    /**
     * @param instructions       the {@code ## Question <name>} template
     * @param forEach            variable holding the list to expand the question over, null for a single question
     * @param criteriaYes        yes-no only: what counts as yes (template), may be null
     * @param criteriaNo         yes-no only: what counts as no (template), may be null
     * @param options            choice only: static options, name to description template
     * @param optionsFrom        choice only: path of a list that supplies further options, may be null
     * @param optionName         template of an option's name when {@code optionsFrom} is used
     * @param optionDescription  template of an option's description when {@code optionsFrom} is used
     * @param levels             score only: ordered levels
     * @param abstain            choice only: the option that means "none of these"
     * @param acceptAt           threshold for acceptance, 0..1
     * @param acceptAtByVendor   threshold per answering vendor, overrides {@code acceptAt}
     * @param rejectAt           yes-no only: probability at or below which "no" is confident; null means half of
     *                           {@code acceptAt}
     * @param rejectAtByVendor   yes-no only: {@code rejectAt} per answering vendor
     * @param minLevel           score only: lowest {@code nearestLevel} that can be accepted, counted from 0
     */
    record Question(String name, Type type, String instructions, String forEach, String criteriaYes,
            String criteriaNo, Map<String, String> options, String optionsFrom, String optionName,
            String optionDescription, List<Level> levels, String abstain, double acceptAt,
            Map<String, Double> acceptAtByVendor, Integer minLevel, Double rejectAt,
            Map<String, Double> rejectAtByVendor) {

        /** The default band: probabilities up to half the acceptance threshold are a confident no. */
        double rejectAtFor(String vendor) {
            Double override = vendor == null ? null : rejectAtByVendor.get(vendor);
            if (override != null) {
                return override;
            }
            return rejectAt != null ? rejectAt : acceptAtFor(vendor) / 2;
        }

        double acceptAtFor(String vendor) {
            Double override = vendor == null ? null : acceptAtByVendor.get(vendor);
            return override != null ? override : acceptAt;
        }
    }
}
