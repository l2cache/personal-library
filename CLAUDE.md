# This is the home for the personal-library application source code.

A personal library lets me ask questions about the books I own, see how different authors answer them, and open the
passage behind each claim.

## Directory structure

```
./personal-library-service - source code of the back-end part of personal library
./personal-library-ui - source code of the front-end part of personal library
./personal-library-application - source code of back-end + front-end wiring. e.g. Docker Compose or any other wiring.
```

## Documentation approach

During project development, do not store project-related information in memory. Store all important information in the
repository.

- Use `CLAUDE.md` to store information on common processes;
- Use the `.claude` directory to store rules, skills, hooks and agents;
- Use the `documentation` directory inside the corresponding part of the personal library:

```
./personal-library-service/documentation/index.md
./personal-library-ui/documentation/index.md
./personal-library-application/documentation/index.md
```
