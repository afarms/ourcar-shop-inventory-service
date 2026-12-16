# ourcar-shop-inventory-service

Serviço de catálogo e estoque de veículos em Java 21. Gerencia cadastro, edição, disponibilidade, reserva, confirmação de venda e liberação. O Inventory responde à SAGA sem acessar credenciais SMTP. O Orchestrator solicita o aviso de retirada após as confirmações de estoque e pedido.

## Stack e dependências

| Dependência | Finalidade |
| --- | --- |
| Spring Boot 3.5.16 / starter-web | API REST e servidor HTTP |
| starter-validation | Validação dos contratos HTTP |
| starter-oauth2-resource-server | Validação de JWT e autorização por grupo |
| AWS SDK v2 SQS e STS | Consumo e publicação no SQS usando credenciais da role IRSA |
| starter-data-jpa | Repositórios, Hibernate, transações e optimistic locking |
| PostgreSQL JDBC | Conexão com PostgreSQL |
| Liquibase | Versionamento do schema por migrations SQL |
| springdoc-openapi-starter-webmvc-ui 2.10.1 | OpenAPI e Swagger UI |
| starter-test | JUnit, AssertJ, Mockito e MockMvc |
| ArchUnit 1.4.1 | Verificação automática das dependências entre camadas |
| Testcontainers PostgreSQL/JUnit | Testes de integração opcionais com PostgreSQL real |

As versões transitivas são gerenciadas pelo parent do Spring Boot.
A linha springdoc foi selecionada conforme as [notas oficiais de versão](https://github.com/springdoc/springdoc-openapi/releases).

## Estrutura

```text
src/main/java/com/vehicleinventory/
  VehicleInventoryApplication.java
  vehicle/
    core/
      entity/          # Modelos imutáveis com invariantes e fábricas de cadastro
      valueobject/     # LicensePlate e Price
      enums/           # VehicleStatus
      exception/       # Recurso ausente e conflito de estado
      gateway/         # Contratos de persistência e paginação sem Spring
      usecase/         # Operações de catálogo e estoque
        inputport/     # Interfaces dos casos de uso e seus contratos de entrada
    interfaceadapter/
      controller/      # Controller Java puro; recebe entradas internas
      dto/             # Representações de saída internas
    presenter/         # Conversão de entidades para DTOs dos adaptadores
    infrastructure/
      configuration/   # Composição dos beans e configuração OpenAPI
      web/             # Rotas, contratos HTTP e tratamento de erros
      messaging/       # Envelopes v1, consumidor SQS e publicador da outbox
      persistence/
        adapter/       # Implementações dos gateways
        entity/        # Entidades JPA separadas do domínio
        mapper/        # Conversões JPA/domínio
        repository/    # Repositórios Spring Data
src/main/resources/db/changelog/
  db.changelog-master.yaml
  sql/
    000001_create_vehicle_model.sql
    000002_create_vehicle_unit.sql
    000003_vehicle_reservations.sql
    000004_inventory_saga_messages.sql
```

O pacote `enums` substitui `enum`, pois `enum` é palavra reservada do Java.
Domínio, casos de uso, presenter e adaptadores internos não dependem de frameworks.
O `VehicleController` depende apenas das interfaces em `core.usecase.inputport`.
Os `Command` de cadastro pertencem a essas interfaces. As implementações ficam
diretamente em `core.usecase`, e `VehicleConfiguration` instancia as classes e
expõe os beans pelos tipos das portas de entrada. Um teste ArchUnit impede que
adaptadores internos, presenters e portas dependam das implementações.
Os resultados dos casos de uso usam entidades imutáveis; o presenter produz DTOs
internos e a camada web produz respostas HTTP próprias.

## Regras e decisões

- `vehicle_model`: UUID gerado pelo serviço, marca, modelo e ano.
  Unicidade de `(brand, model, year)`.
- `vehicle_unit`: UUID, referência obrigatória ao modelo, placa única, cor,
  preço positivo, status `AVAILABLE` e versão inicial zero.
- Cadastro de modelo e de unidade são operações independentes. O modelo deve existir.
- `LicensePlate` segue o código solicitado: remove caracteres não alfanuméricos,
  converte para maiúsculas, aceita placa tradicional ou Mercosul.
  Usa `Locale.ROOT` para normalização estável. Persiste `ABC1234`;
  apresenta também `ABC-1234` em `formattedLicensePlate`.
- `Price` usa `BigDecimal`, exige valor maior que zero e representação exata
  em `NUMERIC(19,2)`, sem arredondar valores silenciosamente.
- Status, UUID e versão são definidos pelo serviço, não são campos dos requests.
- Edição e comandos de estoque bloqueiam a mesma linha com lock pessimista. A entidade JPA mantém o `@Version`.
- Apenas unidades `AVAILABLE` aceitam edição. Ao mudar marca, modelo e ano, o serviço localiza ou cria a combinação pela chave única e altera o `modelId` da unidade.
- Consultas paginadas começam na página 0, com tamanho padrão 20 e máximo 100. Listas com filtro de status ordenam por `price ASC, id ASC`. A consulta sem status mantém ordem por ID. Os modelos da página são carregados em lote.
- A reserva congela o preço e vincula a unidade ao `sagaId` e ao `orderId`. A confirmação e a liberação conferem o vínculo. Uma compensação antecipada impede a reserva tardia. A liberação de `SOLD` requer autorização de compensação no comando.
- Inbox, alteração de estoque e resposta pendente são gravadas no mesmo commit. O consumidor exclui a mensagem do SQS após o commit. O publicador reusa o envelope e o `messageId` persistidos em caso de retry.

## Comandos Make

Execute na raiz do projeto com GNU Make instalado.

| Comando | O que faz |
| --- | --- |
| `make build` | Compila, roda os testes padrão e gera o JAR em `target/`. |
| `make run` | Sobe a API localmente com Maven. Requer um PostgreSQL já em execução. |
| `make up` | Constrói a imagem da API e sobe a API e o PostgreSQL em segundo plano com Docker Compose. |

`make build` e `make run` usam Maven e JDK 21. Para conectar `make run` a um
banco com configuração diferente da padrão, exporte `DB_URL`, `DB_USERNAME`
e `DB_PASSWORD` no terminal antes de executar o comando.

## Compilar e testar sem Docker

Convenção para testes novos e existentes: separar os métodos em `//arrange`
(preparação), `//act` (execução) e `//assert` (resultados esperados).
Adicionar `//verify` quando houver verificação de interações com mocks.
Nos testes de exceção, capturar o erro em `act` e conferir seu tipo em `assert`.
Nos testes HTTP, executar a requisição em `act` e validar a resposta em `assert`.
Os testes ArchUnit avaliam as regras de dependência para proteger a arquitetura;
eles complementam os testes de comportamento e seguem a mesma organização.

Requisitos: JDK 21 e Maven. Confira ambos:

```powershell
java -version
mvn -version
mvn -B -ntp verify
```

O build padrão executa testes de domínio, casos de uso, HTTP com gateways simulados
e arquitetura. Não inicia PostgreSQL nem Docker. Gera o JAR em `target/`.

Se `java -version` apontar para Java 8 e o Maven para Java 21, confira a ordem do
`PATH`. Nesta sessão, `Oracle\Java\java8path` teve prioridade sobre o JDK 21,
apesar de `JAVA_HOME` apontar para o JDK correto. Para a sessão PowerShell atual:

```powershell
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
java -version
```

## Executar com Docker Compose

Na raiz do projeto, suba a API e o PostgreSQL 17 Alpine:

```powershell
docker compose up --build -d
docker compose logs -f app
```

A API fica em `http://localhost:8080` após o Spring Boot concluir a inicialização.
O Compose aguarda o PostgreSQL aceitar conexões antes de iniciar a API.
O volume `vehicle_inventory_data` persiste os dados ao executar `docker compose down`.

Se já houver dados em um volume criado com a imagem anterior (`postgres:17`),
defina `POSTGRES_IMAGE=postgres:17` no `.env` antes de reutilizar esse volume.
Para migrar esses dados para Alpine, exporte com `pg_dump` na imagem anterior
e restaure em um volume inicializado pela imagem Alpine.

## Executar a aplicação com Maven

É necessário um PostgreSQL acessível. Para subir somente o banco pelo Compose:

```powershell
docker compose up -d --wait postgres
mvn spring-boot:run
```

Os valores padrão são exclusivamente para desenvolvimento local. Para outro banco,
configure as variáveis de ambiente antes de iniciar:

```powershell
$env:DB_URL = "jdbc:postgresql://localhost:5432/vehicle_inventory"
$env:DB_USERNAME = "vehicle_inventory"
$env:DB_PASSWORD = "local_inventory_password"
mvn spring-boot:run
```

`SERVER_PORT` permite mudar a porta publicada da API pelo Compose ou a porta
da aplicação quando executada diretamente com Maven.
`.env.example` documenta variáveis do Compose; copiar para `.env` é opcional.
Spring Boot não carrega `.env` automaticamente: exporte as variáveis no terminal.
`DB_PORT` altera a porta publicada pelo Compose; ajuste `DB_URL` de acordo.

- Swagger UI: http://localhost:8080/swagger-ui.html
- OpenAPI JSON: http://localhost:8080/v3/api-docs

O Liquibase aplica as migrations no startup. Hibernate usa `ddl-auto: validate`,
validando o schema sem criá-lo ou alterá-lo.

## Rotas e exemplos

| Método | Rota | Resultado |
| --- | --- | --- |
| POST | /api/v1/vehicle-models | Cadastra modelo (201 + Location) |
| GET | /api/v1/vehicle-models/{id} | Consulta modelo |
| GET | /api/v1/vehicle-models?page=0&size=20 | Lista modelos |
| POST | /api/v1/vehicle-units | Cadastra unidade (201 + Location) |
| GET | /api/v1/vehicle-units/{id} | Consulta unidade |
| PATCH | /api/v1/vehicle-units/{id} | Edita cor, preço ou modelo de uma unidade disponível |
| GET | /api/v1/vehicle-units?status=AVAILABLE | Lista disponíveis por preço crescente |
| GET | /api/v1/vehicle-units?status=SOLD | Lista vendidas por preço crescente |

Os filtros opcionais `status`, `modelId` e `licensePlate` são cumulativos. A resposta inclui marca, modelo, ano, cor, preço, placa e status. No PATCH, envie pelo menos um campo. Para reatribuir o modelo, envie `brand`, `model` e `year` juntos.

Envie o JWT de acesso no cabeçalho `Authorization: Bearer <token>`. Cadastro e edição exigem `ADMIN`. Consultas exigem `ADMIN` ou `CUSTOMER`.

```powershell
$inventoryHeaders = @{ Authorization = "Bearer $env:INVENTORY_ACCESS_TOKEN" }
Invoke-RestMethod "http://localhost:8080/api/v1/vehicle-units?status=AVAILABLE" -Headers $inventoryHeaders
```

No perfil `local`, o SQS fica desativado. Faça login no Register e use o access token com a mesma `AUTH_LOCAL_JWT_SECRET` nos dois serviços.

## Produção AWS

| Variável | Valor |
| --- | --- |
| `SPRING_PROFILES_ACTIVE` | `prod` |
| `AWS_REGION` | Região das filas |
| `AUTH_ISSUER`, `AUTH_JWKS_URI` | Emissor e endereço interno do JWKS do Register. A audiência padrão é `ourcar-shop-api`. |
| `DB_HOST`, `DB_PASSWORD` | DNS do RDS e senha do usuário do Inventory |
| `DB_SSL_ROOT_CERT` | Caminho do bundle CA do RDS montado no contêiner |
| `DB_PORT`, `DB_USERNAME` | Padrões `5432` e `inventory_user` |
| `INVENTORY_COMMAND_QUEUE_URL` | URL de `vehicle-inventory-command-queue` |
| `ORCHESTRATOR_COMMAND_QUEUE_URL` | URL de `orchestrator-command-queue` |

O perfil `prod` conecta ao banco `ourcar_shop_inventory_db` com `sslmode=verify-full`. A ServiceAccount do EKS usa a role IRSA do Inventory para consumo e publicação no SQS. O SDK usa as credenciais temporárias do pod.

Listagens retornam `items`, `page`, `size`, `totalElements` e `totalPages`.
Erros usam `ProblemDetail`: 400 para entrada inválida, 404 para recurso ausente
e 409 para conflito de integridade ou versão. Erros de validação incluem `errors`
por campo. Detalhes SQL não são expostos.

## Migrations Liquibase

Os DDLs ficam em SQL formatado do Liquibase; o YAML apenas declara a ordem dos includes.
A sequência de seis dígitos é uma convenção deste projeto, não uma exigência do Liquibase.

Cada arquivo contém `--liquibase formatted sql`, um changeset como
`--changeset vehicle-inventory:000001`. Os changesets iniciais incluem rollback explícito.
A identidade de um changeset usa ID, autor e caminho do arquivo.

Para evoluir, adicione um novo SQL numerado e um include no master.
Não renomeie nem edite migrations já aplicadas; crie novas.
Os rollbacks iniciais removem tabelas e dados e não são executados automaticamente.

## Testes de integração

Com Docker disponível:

```powershell
mvn -B -ntp -Pintegration clean verify
```

O Testcontainers cria um PostgreSQL 17 isolado. O perfil valida migrations, constraints, paginação por preço, reatribuição concorrente de modelo, reserva concorrente, compensação fora de ordem e reentrega idempotente dos comandos.

## JaCoCo e SonarQube Cloud

O comando acima reúne a cobertura dos testes unitários e do `VehicleInventoryIT`. Abra `target/site/jacoco/index.html` para consultar o relatório local. O scanner importa `target/site/jacoco/jacoco.xml`.

1. No [projeto Inventory](https://sonarcloud.io/dashboard?id=afarms_ourcar-shop-inventory-service), abra **Administration → Analysis Method** e desative **Automatic Analysis**.
2. Em **Access Tokens → Personal Tokens**, use um token válido de uma conta com permissão para analisar o projeto. Guarde o valor como `SONAR_TOKEN` nos [segredos do repositório](https://github.com/afarms/ourcar-shop-inventory-service/settings/secrets/actions). O CI roda fora do ambiente `prod`.
3. Abra um PR interno para `main`. No [CI](.github/workflows/ci.yml), confira o artefato `jacoco-inventory`, a importação do XML e o Quality Gate. PRs de forks e do Dependabot executam apenas os testes e a cobertura.
4. Após o merge, consulte **Measures → Coverage**. Selecione **Overall Code** para o projeto inteiro ou **New Code** para as alterações recentes.

## Publicação

Cada push na `main` inicia o [CI/CD](.github/workflows/cd.yml). O job `verify` chama o CI para o commit integrado. Testes com falha, token ausente, reprovação do Quality Gate ou espera superior a 300 segundos pelo Sonar bloqueiam o job `publish`.

O CD monta a imagem com o JAR validado na mesma execução, usando o estágio `verified`. Se a tag imutável do commit já existir no ECR, o CD reutiliza a imagem. O build local com `docker build .` continua compilando o código-fonte.

Execute `ci.yml` manualmente na `main` para atualizar a análise sem publicar. A execução manual de `cd.yml` valida antes de publicar no ECR. Desmarque `deploy_to_eks` para pular a atualização do EKS.
