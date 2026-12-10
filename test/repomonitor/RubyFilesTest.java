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
}
