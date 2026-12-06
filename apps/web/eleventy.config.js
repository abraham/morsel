export default function (eleventyConfig) {
  eleventyConfig.addPassthroughCopy('src/assets');
  eleventyConfig.addWatchTarget('../../CHANGELOG.md');
  eleventyConfig.addWatchTarget('../../PRIVACY.md');
  eleventyConfig.addWatchTarget('../../TERMS.md');

  return {
    dir: {
      input: 'src',
      output: '_site',
      includes: '_includes',
      data: '_data',
    },
    templateFormats: ['njk', 'md', 'html'],
    htmlTemplateEngine: 'njk',
    markdownTemplateEngine: 'njk',
  };
}
