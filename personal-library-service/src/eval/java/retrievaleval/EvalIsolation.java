package retrievaleval;

import java.util.List;

import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;

/**
 * Keeps the application's start-up repairs away from the copy: they complete books that were stored but not identified
 * (model calls and writes) and mark interrupted answers as failed. They belong to a running application; the evaluation
 * reads the library and must not change it. The two beans are removed after the component scan and before any is created.
 * A bean that is no longer there stops the start, so a rename in the application cannot silently bring a repair back.
 */
final class EvalIsolation implements BeanFactoryPostProcessor {

    /** Bean class names of the start-up repairs. */
    static final List<String> REPAIRS = List.of("com.personallibrary.catalog.IdentificationRecovery",
            "com.personallibrary.conversation.InterruptedAnswers");

    @Override
    public void postProcessBeanFactory(ConfigurableListableBeanFactory beanFactory) throws BeansException {
        BeanDefinitionRegistry registry = (BeanDefinitionRegistry) beanFactory;
        for (String className : REPAIRS) {
            String found = null;
            for (String name : registry.getBeanDefinitionNames()) {
                BeanDefinition definition = registry.getBeanDefinition(name);
                if (className.equals(definition.getBeanClassName())) {
                    found = name;
                    break;
                }
            }
            if (found == null) {
                throw new IllegalStateException("The start-up repair " + className + " is not a bean of the application any more; "
                        + "update EvalIsolation so that no repair runs against the database copy");
            }
            registry.removeBeanDefinition(found);
        }
    }
}
