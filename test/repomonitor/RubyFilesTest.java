package repomonitor;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static repomonitor.PythonFilesTest.names;
import static repomonitor.PythonFilesTest.unread;

class RubyFilesTest {

    @Test
    void readsGemsAndGroups() {
        Dependencies.Parsed p = RubyFiles.parse("""
                # frozen_string_literal: true
                source "https://rubygems.org"

                gem "rails", "~> 8.0"
                gem 'pg'
                gem "bootsnap", require: false # boot

                group :development, :test do
                  gem "rspec-rails"
                  platforms :mri do
                    gem "debug"
                  end
                  gem "rubocop"
                end

                group :production do
                  gem "lograge"
                end

                gem "capybara", group: :test
                gem "x", "~> 1.0", ">= 1.0.2", require: false
                """);
        assertEquals("rubygems", p.ecosystem());
        assertEquals(List.of("rails", "pg", "bootsnap", "rspec-rails(dev)", "debug(dev)", "rubocop(dev)", "lograge",
                "capybara(dev)", "x"), names(p));
        assertEquals("~> 8.0", p.deps().get(0).spec());
        assertEquals("~> 1.0", p.deps().get(8).spec());
    }

    @Test
    void githubGitPathSource() {
        Dependencies.Parsed p = RubyFiles.parse("""
                gem "a", github: "o/a"
                gem "b", git: "https://github.com/o/b.git"
                gem "c", git: "https://gitlab.com/o/c"
                gem "d", path: "../d"
                source "https://gems.corp" do
                  gem "e"
                end
                gem "f", source: "https://gems.corp"
                gemspec
                """);
        assertEquals(List.of("a", "b"), names(p));
        assertEquals("https://github.com/o/a", p.deps().get(0).spec());
        assertEquals(List.of("c -> " + NpmRegistry.NON_REGISTRY, "d -> " + NpmRegistry.NON_REGISTRY,
                "e -> not on rubygems.org (source https://gems.corp)", "f -> not on rubygems.org (source https://gems.corp)",
                "gemspec -> gemspec: dependencies are in the .gemspec file, which is code"), unread(p));
    }

    @Test
    void parenthesesAndGroupsOption() {
        Dependencies.Parsed p = RubyFiles.parse("""
                gem("y", "1.2")
                gem "z", groups: [:development, :test]
                group "test" do
                  gem "w"
                end
                """);
        assertEquals(List.of("y", "z(dev)", "w(dev)"), names(p));
        assertEquals("1.2", p.deps().get(0).spec());
    }

    @Test
    void skipsWhatTextCannotRead() {
        Dependencies.Parsed p = RubyFiles.parse("""
                gem name_var
                eval_gemfile "other.rb"
                if ENV["X"]
                  gem "v"
                end
                gem "u", :require => false, :group => :test
                """);
        assertEquals(List.of("v", "u(dev)"), names(p));
        assertEquals(List.of(), unread(p));
    }

    @Test
    void oneLineBlocks() {
        Dependencies.Parsed p = RubyFiles.parse("""
                group :test do gem 'rspec' end
                group :development do
                  if ENV["X"] then gem 'a' end
                  gem 'b'
                end
                gem 'prod'
                """);
        assertEquals(List.of("rspec(dev)", "a(dev)", "b(dev)", "prod"), names(p));
    }

    @Test
    void multiLineGemCalls() {
        Dependencies.Parsed p = RubyFiles.parse("""
                gem 'mg2',
                  group: :test
                gem 'x',
                  github: 'o/x'
                gem 'y',
                  path: 'engines/y'
                gem 'z'
                """);
        assertEquals(List.of("mg2(dev)", "x", "z"), names(p));
        assertEquals("https://github.com/o/x", p.deps().get(1).spec());
        assertEquals(List.of("y -> " + NpmRegistry.NON_REGISTRY), unread(p));
    }

    @Test
    void pathGitGithubBlocks() {
        Dependencies.Parsed p = RubyFiles.parse("""
                path 'engines' do
                  gem 'admin'
                end
                git 'https://gitlab.com/o/r' do
                  gem 'g'
                end
                github 'o/r' do
                  gem 'h'
                end
                git 'https://github.com/o/k.git' do
                  gem 'k'
                end
                gem 'after'
                """);
        assertEquals(List.of("h", "k", "after"), names(p));
        assertEquals("https://github.com/o/r", p.deps().get(0).spec());
        assertEquals("https://github.com/o/k.git", p.deps().get(1).spec());
        assertEquals(List.of("admin -> " + NpmRegistry.NON_REGISTRY, "g -> " + NpmRegistry.NON_REGISTRY), unread(p));
    }

    @Test
    void gemWithItsOwnBlock() {
        Dependencies.Parsed p = RubyFiles.parse("""
                group :test do
                  gem 'blk' do
                  end
                  gem 'after'
                end
                gem 'prod'
                """);
        assertEquals(List.of("blk(dev)", "after(dev)", "prod"), names(p));
    }

    @Test
    void modifiersCommentsHeredocsAndAssignedIf() {
        Dependencies.Parsed p = RubyFiles.parse("""
                gem 'm' if ENV['X']
                gem 'n', '~> 1.0' unless ENV['CI']
                =begin
                gem 'hidden'
                =end
                note = <<~EOS
                  gem 'in_heredoc'
                EOS
                group :test do
                  db = if ENV['PG']
                    'pg'
                  else
                    'sqlite3'
                  end
                  gem 'q'
                end
                gem 'prod'
                """);
        assertEquals(List.of("m", "n", "q(dev)", "prod"), names(p));
        assertEquals("", p.deps().get(0).spec());
        assertEquals("~> 1.0", p.deps().get(1).spec());
    }

    @Test
    void unclosedHeredocOrCommentKeepsLaterGems() {
        assertEquals(List.of("rails", "pg"), names(RubyFiles.parse("""
                $LOAD_PATH <<File.expand_path('lib')
                gem 'rails'
                gem 'pg'
                """)));
        assertEquals(List.of("a"), names(RubyFiles.parse("""
                =begin
                gem 'a'
                """)));
    }

    @Test
    void ifInsideStringsOrKeywordsOpensNothing() {
        Dependencies.Parsed p = RubyFiles.parse("""
                group :test do
                  warn "set X=(if needed)"
                  foo(if: true)
                  gem 'rspec'
                end
                gem 'prod'
                """);
        assertEquals(List.of("rspec(dev)", "prod"), names(p));
    }
}
