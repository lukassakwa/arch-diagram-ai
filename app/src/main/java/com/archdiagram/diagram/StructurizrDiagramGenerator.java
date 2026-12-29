package com.archdiagram.diagram;

import com.archdiagram.model.ArchitectureModel;
import com.archdiagram.model.InfraNode;
import com.archdiagram.model.Relation;
import com.archdiagram.model.Roles;
import com.archdiagram.model.ServiceContract;
import com.structurizr.Workspace;
import com.structurizr.model.Container;
import com.structurizr.model.DeploymentNode;
import com.structurizr.model.Model;
import com.structurizr.model.Person;
import com.structurizr.model.SoftwareSystem;
import com.structurizr.model.StaticStructureElement;
import com.structurizr.view.ContainerView;
import com.structurizr.view.DeploymentView;
import com.structurizr.view.SystemContextView;
import com.structurizr.view.ViewSet;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Buduje diagramy Container i Deployment z {@link ArchitectureModel}, bez udzialu LLM. */
public final class StructurizrDiagramGenerator {

    public static final String CONTAINER_VIEW_KEY = "containers";
    public static final String DEPLOYMENT_VIEW_KEY = "deployment";
    public static final String SYSTEM_CONTEXT_VIEW_KEY = "context";

    private static final String SERVICE_TECHNOLOGY = "Spring Boot";
    private static final String DEFAULT_SERVICE_DESCRIPTION = "Mikroserwis Spring Boot.";
    private static final String DEFAULT_INFRA_DESCRIPTION = "Infrastruktura z docker-compose.";
    private static final String DEFAULT_EXTERNAL_DESCRIPTION = "System zewnetrzny.";
    private static final String DEFAULT_PERSON_DESCRIPTION = "Aktor zewnetrzny.";

    private static final String ACTOR_ROLE = "actor";

    public Workspace build(ArchitectureModel model) {
        String systemName = model.system() != null ? model.system() : "System";
        Workspace workspace = new Workspace(systemName,
            "Wygenerowano automatycznie z ArchitectureModel (bez udzialu LLM).");
        Model m = workspace.getModel();
        SoftwareSystem system = m.addSoftwareSystem(systemName, "System wykryty poleceniem analyze.");

        Map<String, Container> containersById = new HashMap<>();
        Map<String, Person> personsById = new HashMap<>();
        Map<String, StaticStructureElement> elementsById = new HashMap<>();

        for (ServiceContract service : model.services()) {
            Container container = system.addContainer(service.serviceId(),
                service.responsibility() != null ? service.responsibility()
                    : service.role() != null ? service.role() : DEFAULT_SERVICE_DESCRIPTION,
                SERVICE_TECHNOLOGY);
            containersById.put(service.serviceId(), container);
            elementsById.put(service.serviceId(), container);
        }
        for (InfraNode infra : model.infra()) {
            if (ACTOR_ROLE.equalsIgnoreCase(infra.role())) {
                Person person = m.addPerson(infra.id(), DEFAULT_PERSON_DESCRIPTION);
                personsById.put(infra.id(), person);
                elementsById.put(infra.id(), person);
                continue;
            }
            if (Roles.EXTERNAL.equals(infra.role())) {
                elementsById.put(infra.id(), m.addSoftwareSystem(infra.id(), DEFAULT_EXTERNAL_DESCRIPTION));
                continue;
            }
            Container container = system.addContainer(infra.id(),
                infra.role() != null ? infra.role() : DEFAULT_INFRA_DESCRIPTION,
                infra.technology());
            containersById.put(infra.id(), container);
            elementsById.put(infra.id(), container);
        }

        Set<String> personIdsUsingSystem = new LinkedHashSet<>();
        for (Relation relation : model.relations()) {
            StaticStructureElement from = elementsById.get(relation.from());
            StaticStructureElement to = elementsById.get(relation.to());
            if (from != null && to != null && !(to instanceof Person)) {
                from.uses(to, relation.label(), relation.protocol(), null);
            }
            if (personsById.containsKey(relation.from()) && to instanceof Container) {
                personIdsUsingSystem.add(relation.from());
            }
        }
        for (String personId : personIdsUsingSystem) {
            personsById.get(personId).uses(system, "Korzysta z systemu.");
        }

        ViewSet views = workspace.getViews();
        ContainerView containerView = views.createContainerView(system, CONTAINER_VIEW_KEY);
        containerView.addAllElements();

        DeploymentNode host = m.addDeploymentNode("Docker Host",
            "Pojedynczy host uruchamiajacy wszystkie kontenery z docker-compose.", "Docker");
        containersById.values().forEach(host::add);

        DeploymentView deploymentView = views.createDeploymentView(system, DEPLOYMENT_VIEW_KEY);
        deploymentView.addAllDeploymentNodes();

        SystemContextView contextView = views.createSystemContextView(system, SYSTEM_CONTEXT_VIEW_KEY);
        contextView.addAllElements();

        return workspace;
    }
}
