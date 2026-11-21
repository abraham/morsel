// Conventional Commits (https://www.conventionalcommits.org), checked by the `commitlint` job in
// .github/workflows/ci.yml for every pull request commit and the pull request title.
export default {
  extends: ['@commitlint/config-conventional'],
  rules: {
    // Long URLs in bodies and footers (e.g. Dependabot release notes) shouldn't fail CI.
    'body-max-line-length': [1, 'always', 100],
    'footer-max-line-length': [1, 'always', 100],
  },
};
